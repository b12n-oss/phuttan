# Architecture

phuttan is eight small namespaces on top of libmariadb's C API. It registers itself with jolt-lang/db's driver registry, and the shim there gives next.jdbc, clojure.jdbc and `java.sql.DriverManager` a MySQL driver without any of them knowing about phuttan. About 1,100 lines of Clojure in `src/phuttan/`.

## The namespaces

| Namespace | What it does |
|---|---|
| `phuttan.jdbc` | Registers the `:mysql` driver with the shim's `register-driver!`. It's the one you require |
| `phuttan.mysql` | The core: connect, close, execute and batch over the text protocol. A connection handle is a tagged table holding the `MYSQL` pointer and the session facts |
| `phuttan.spec` | Turns a URI or a map into one normalized spec, and refuses what it doesn't know. Nothing it throws holds the input, the userinfo or the password |
| `phuttan.sql` | A linear tokenizer. It finds where strings, identifiers and comments start and end, and inlines parameters as literals |
| `phuttan.read-only` | The client-side allowlist that decides whether a statement may run on a read-only connection |
| `phuttan.types` | Decodes one result cell into a Jolt value, by the field's type code and charset |
| `phuttan.ffi` | The libmariadb binding: one `ffi/defcfn` per C function, the library loader and a few helpers |
| `phuttan.error` | The one way a SQL-level error is thrown, an `ex-info` marked `:jdbc/sql-error` |

Requiring `phuttan.ffi` doesn't load the library. `ensure-loaded!` does that on the first connection, and the bindings resolve at their first call, the way jolt-lang/db's `pg.clj` does it for libpq.

## How a statement flows

```mermaid
flowchart TD
    app["Your code<br/>next.jdbc / clojure.jdbc / DriverManager"]
    shim["jolt-lang/db shim<br/>db.jdbc-shim"]
    reg["phuttan.jdbc<br/>registered :mysql driver"]
    core["phuttan.mysql<br/>execute-any"]
    sqlns["phuttan.sql<br/>inline parameters"]
    ro["phuttan.read-only<br/>allowlist check"]
    ffi["phuttan.ffi<br/>jolt.ffi bindings"]
    lib["libmariadb"]
    srv[("MySQL or MariaDB")]
    types["phuttan.types<br/>decode cells"]

    app --> shim
    shim -->|"driver hooks"| reg
    reg --> core
    core --> sqlns
    sqlns --> ro
    ro --> ffi
    ffi --> lib
    lib --> srv
    srv -->|"rows as bytes"| lib
    lib --> ffi
    ffi --> types
    types -->|"labels and rows"| shim
```

In words, a call such as `(jdbc/execute! ds ["select * from pets where name = ?" "Mali"])` goes like this:

1. next.jdbc hands the connection spec and the SQL to the jolt-lang/db shim. The shim finds the driver whose URI prefix or vendor name matches, which is the `:mysql` entry `phuttan.jdbc` registered, and calls its hooks: `:connect`, `:query-raw`, `:update`, `:execute-any`, `:execute-batch` and the read-only pair.
2. `connect` parses the spec with `phuttan.spec`, sets the libmariadb options (timeouts, TLS, plugin directory, reconnect off), opens the connection and switches it to utf8mb4. For a read-only spec it also runs `SET SESSION TRANSACTION READ ONLY` and reads the variable back.
3. `execute-any` reads the session's `NO_BACKSLASH_ESCAPES` flag, then `phuttan.sql` tokenizes the SQL and replaces each `?` with a literal, escaping strings through `mysql_real_escape_string`.
4. On a read-only connection, `phuttan.read-only` checks the finished text. A refusal throws before anything is sent.
5. `mysql_real_query` sends it. The result set is stored, each row's cells are read as bytes with their lengths, and `phuttan.types` decodes each cell by the field's type code. Extra result sets from a `CALL` are read and discarded, because an unread one makes the next statement fail with error 2014.
6. The shim gets labels and rows back, or a count and an `insert_id` for a write, and next.jdbc shapes them into maps.

`execute-batch` runs the statement once per parameter group, in one transaction unless the session is already inside one, and rolls back if any group fails.

## Why the text protocol

phuttan sends one finished SQL string per statement and reads rows as text. The alternative, `MYSQL_BIND` prepared statements, needs a C struct filled in per parameter and per result column, with buffer and length bookkeeping that's easy to get wrong across an FFI boundary. The text protocol needs a handful of simple calls: `mysql_real_escape_string`, `mysql_real_query`, `mysql_store_result`, `mysql_fetch_row` and `mysql_fetch_lengths`. Generated keys come from `mysql_insert_id`.

The cost is that parameters aren't separated from the SQL on the wire. libmariadb's own escaping makes that safe, which is why the connection is pinned to utf8mb4 and `SET NAMES` is off limits. It also means error text can quote the SQL with the parameters in it. Prepared statements may come later, if at all.

The classic protocol was also a deliberate choice over the X DevAPI. Aurora, the real target, likely has no X Plugin.

## The read-only design

Read-only mode relies on two layers so that neither is a single point of failure: the server session setting, verified by reading `@@session.transaction_read_only` back, and the client allowlist over the first keyword of every statement. The allowlist is deny-by-default and works on tokens from `phuttan.sql`, which is why a `?` or a keyword inside a string or comment can't fool it. See [Read-only mode](read-only.md) for the rules.

## Error handling

Every thrown error goes through `phuttan.error/sql-error!`, which marks it `:jdbc/sql-error` so the shim turns it into a `java.sql.SQLException`. A libmariadb error also carries `:jdbc/error-code` and `:jdbc/sql-state`, which the shim hands to `getErrorCode` and `getSQLState`. Messages name the host, user and database but never the password, a URI or the SQL. That's why the unknown-parameter error lists the accepted keys and doesn't echo yours.

## TLS callback

For `:ca-only`, phuttan installs a verification callback through libmariadb's `tls-verification-callback` option. It's made once per process and kept so it's never collected, and it runs inside the blocking connect call. libmariadb's own check is called with the hostname bit cleared, so the chain and the validity period still count. Nothing may throw out of a C callback, so any exception answers 1, which means failure.
