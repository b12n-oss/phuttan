<p align="center"><img src="docs/images/logo.svg" alt="phuttan logo: a cotton rose whose five petals shade from white through pink to red around a yellow staminal column" width="128"></p>

<h1 align="center">phuttan</h1>

phuttan is a MySQL and MariaDB driver for [Jolt](https://github.com/jolt-lang/jolt).
It binds libmariadb through `jolt.ffi`, so Clojure code that talks to MySQL
through next.jdbc can run on Jolt without a JVM or a JDBC driver.

The name is พุดตาน, the Confederate rose. Its flowers open white in the
morning and turn pink, then red, by evening.

It's private while it's young.

## Install

phuttan needs libmariadb, the C client library from `mariadb-connector-c`.

```sh
brew install mariadb-connector-c
```

On macOS it looks in the Homebrew prefixes first, then falls back to the system
loader. On other systems it tries `libmariadb.so.3` and `libmariadb.so`. Two
environment variables override the search:

- `PHUTTAN_LIBMARIADB` is the full path of the library. When it's set and
  fails to load, phuttan stops there and doesn't try the other places.
- `PHUTTAN_PLUGIN_DIR` is the directory libmariadb loads its authentication
  plugins from, such as `caching_sha2_password`. When a plugin can't be loaded,
  the connect error names the directory it looked in. Plugins stay loaded for the
  life of the process.

The driver plugs into a driver registry that jolt-lang/db doesn't have yet. Until
it's accepted upstream, `deps.edn` pins jolt-lang/db to the `develop` branch of the
fork [burinc/db](https://github.com/burinc/db/tree/develop), which is upstream
`main` plus the registry. jolt-lang/time comes from the `develop` branch of the
fork [burinc/time](https://github.com/burinc/time/tree/develop) the same way, so
you get the two `DateTimeFormatter` fixes listed under Known gaps while they wait
for review upstream. Both are pinned by sha, and a clone builds with nothing else checked out.
To work on the registry itself, point the dependency at a local checkout with a
`:local/root` override.

## Usage

Require `phuttan.jdbc` before the first connection. It registers the driver and
loads `db.jdbc` for you. Without it, a `mysql://` URI is refused with "no driver
registered for mysql:".

```clojure
(require '[phuttan.jdbc]
         '[next.jdbc :as jdbc]
         '[next.jdbc.sql :as sql])

(def ds {:dbtype "mysql" :host "127.0.0.1" :port 3306
         :dbname "app" :user "app" :password "secret"})

(jdbc/execute! ds ["create table if not exists pets
                    (id int auto_increment primary key, name varchar(40))"])
(sql/insert! ds :pets {:name "Mali"})
;; => {:GENERATED_KEY 1}
(jdbc/execute! ds ["select * from pets where name = ?" "Mali"])
;; => [{:id 1, :name "Mali"}]

;; the same connection as a URI
(jdbc/execute! "mysql://app:secret@127.0.0.1:3306/app" ["select 1 as one"])
;; => [{:one 1}]
```

clojure.jdbc and `java.sql.DriverManager` work too. `DriverManager/getConnection`
ignores its Properties argument, so put the credentials and options in the URL.

phuttan runs the text protocol and writes parameters into the SQL itself, escaped
by libmariadb. It doesn't use server-side prepared statements. Server error text
can quote the SQL with the parameters in it, so don't log it where the values
matter.

Don't change the character set with `SET NAMES`. The connection is utf8mb4 and the
escaping assumes it.

## Connection options

A connection is a map or a URI. The URI forms are `mysql://` and `mariadb://`,
with an optional `jdbc:` in front:

```
mysql://user:password@host:port/dbname?read-only=true&ssl-ca=/path/ca.pem
```

The user and password are percent-encoded, which matters for `@`, `/`, `?`, `&`,
`%` and `#`. A raw `@` after the host is refused instead of guessed at.

| Map key | URI parameter | Meaning |
|---|---|---|
| `:dbtype`, `:subprotocol` or `:vendor` | the scheme | `mysql` or `mariadb` |
| `:host` | host | Default `127.0.0.1`. `localhost` makes libmariadb use a Unix socket instead of TCP |
| `:port` | port | Default 3306 |
| `:dbname` or `:name` | path | Database to select |
| `:user` | `user` | |
| `:password` | `password` | |
| `:read-only` | `read-only` | `true` opens a read-only connection, see below |
| `:ssl-ca` | `ssl-ca` | Path of a CA bundle |
| `:ssl-verify` | `ssl-verify` | `:full` (default), `:ca-only` or `:none` |
| `:connect-timeout` | `connect-timeout` | Seconds. Default 10 |
| `:read-timeout` | `read-timeout` | Seconds. Unset by default |
| `:write-timeout` | `write-timeout` | Seconds. Unset by default |

Timeouts are whole seconds and must be positive, so `0` is refused. Nothing is
set for the read and write timeouts unless you ask, so a server that stops
answering blocks a query forever. Set `:read-timeout` for anything that talks
over a network you don't control.

In a URI, parameters Connector/J takes, like `useSSL` or `serverTimezone`, are
refused. So is any other unknown parameter, and the error lists the accepted ones
without echoing what you sent, since a bad key can be the tail of a password. A
map works differently: keys phuttan doesn't use are ignored, because next.jdbc
and clojure.jdbc maps carry keys of their own, like `:classname`.

## Types

| MySQL type | Jolt value |
|---|---|
| TINYINT, SMALLINT, MEDIUMINT, INT, BIGINT, YEAR | integer |
| TINYINT(1) | boolean |
| BIGINT UNSIGNED past the Long range | bigint |
| FLOAT, DOUBLE | double |
| DECIMAL | BigDecimal |
| DATE | `java.time.LocalDate` |
| DATETIME, TIMESTAMP | `java.time.LocalDateTime`, with no zone |
| TIME | `java.time.LocalTime` |
| CHAR, VARCHAR, TEXT, ENUM, SET | string |
| BINARY, VARBINARY, BLOB | bytes |
| BIT | bytes |
| JSON | string |

BIT reads as bytes, where Connector/J gives a boolean for BIT(1).

A zero date such as `0000-00-00`, a date that doesn't exist (`2026-02-30`), and a
TIME that's negative or 24 hours or longer all come back as the string the server
sent, so one odd cell doesn't fail the row.

Going the other way, an `Instant` is sent as its UTC wall-clock time. Whether a
TIMESTAMP column then reads back as the same instant depends on the session
`time_zone`. A keyword parameter is sent as its name without the namespace.

## Generated keys

An INSERT answers `{:GENERATED_KEY n}`, where `n` is libmariadb's `insert_id`, the
first id the statement generated:

```clojure
(sql/insert! ds :pets {:name "Mali"})               ;; => {:GENERATED_KEY 1}
(sql/insert-multi! ds :pets [:name] [["a"] ["b"]])  ;; => [{:GENERATED_KEY 2}]
```

A multi-row INSERT gives the first id only, and `insert-multi!` returns one key per
statement or chunk, where Connector/J returns one per row. Through clojure.jdbc the
label is lower case, `:generated_key`.

## Transaction isolation

`with-transaction {:isolation :serializable}`, clojure.jdbc's `:isolation-level`
and `setTransactionIsolation` send the level to the server as the session's
level, and `getTransactionIsolation` reads it back from
`@@transaction_isolation`, or from `@@tx_isolation` on MariaDB before 11.1.
A level set at the start of a transaction applies to that transaction, and
clojure.jdbc puts the old one back when it ends:

```clojure
(jdbc/with-transaction [tx ds {:isolation :read-committed}]
  (jdbc/execute! tx ["select * from pets"]))   ;; runs at READ COMMITTED
```

MySQL fixes a transaction's level when it begins, and the shim has already sent
BEGIN by the time the level arrives. So while nothing else has run in that
transaction, phuttan commits it empty and begins it again at the new level. Once
a statement has run, the work stays in the transaction and the new level starts
with the next one, as with Connector/J. Levels other than JDBC's four (1, 2, 4
and 8) are refused. A read-only connection accepts a level too, and stays read-only.

## Read-only mode

Open with `:read-only true` and two checks apply:

1. The server session is set `READ ONLY` and phuttan reads
   `@@session.transaction_read_only` back. If it isn't 1, the open fails. That
   variable exists from MySQL 5.7.20 and MariaDB 11.1, so older MariaDB can't open
   read-only.
2. A client-side allowlist looks at every statement before it goes out.

The allowlist takes SELECT, SHOW, DESCRIBE or DESC, EXPLAIN, `WITH ... SELECT`, and
transaction control (BEGIN, START TRANSACTION, COMMIT, ROLLBACK, SAVEPOINT).
Everything else is refused: SET, CALL, LOAD, `INTO OUTFILE` and `INTO DUMPFILE`,
executable comments (`/*! ... */`), more than one statement, and anything with an
unterminated string or comment. `SELECT ... INTO @var` is fine.

EXPLAIN, DESCRIBE and DESC take an inner statement, which gets checked itself, or
a table name (`t` or `db.t`) with at most one column. `EXPLAIN FOR CONNECTION n`
and `EXPLAIN FOR SCHEMA s <statement>` pass as well. A bare `EXPLAIN` and any
other form are refused.

```clojure
(with-open [c (jdbc/get-connection (assoc ds :read-only true))]
  (jdbc/execute! c ["select count(*) as n from pets"])  ;; => [{:n 1}]
  (jdbc/execute! c ["delete from pets"]))
;; throws java.sql.SQLException:
;; read-only connection: refused a DELETE statement
```

The refusal names the keyword and never the SQL. `setReadOnly(false)` on a read-only
connection throws, and auto-reconnect is switched off so a dropped link can't
quietly start a fresh, writable session. A read-only open is also refused when
the server's `sql_mode` includes `ANSI_QUOTES`, because the client check then can't
tell where a string ends.

`with-transaction {:read-only true}` on a connection opened writable gets the
client check only. The server session stays as it was. The connection goes back
to writable when the transaction ends.

The allowlist is a tripwire against mistakes, so give the database user only the
grants it needs as well.

## TLS

`:ssl-verify` picks how much of the server's certificate is checked:

- `:full` is the default. For a remote host, libmariadb checks the chain and the
  hostname. For `127.0.0.1` it skips the hostname check, and skips the chain
  check too unless you gave `:ssl-ca`.
- `:ca-only` needs `:ssl-ca`. It checks the chain and the validity period, and
  skips only the hostname match.
- `:none` turns verification off even when `:ssl-ca` is set. With no CA at all it
  drops TLS and connects in the clear.

## Aurora

Open Aurora MySQL like this, with the cluster endpoint, database, user and
password filled in:

```clojure
(def aurora {:dbtype "mysql"
             :host "<cluster-endpoint>" :dbname "<database>"
             :user "<user>" :password "<password>"
             :read-only true
             :ssl-ca "/path/to/global-bundle.pem"
             :ssl-verify :ca-only})
```

Always open with `:read-only true`. Download the RDS global certificate bundle
from AWS yourself and point `:ssl-ca` at it. `:ca-only` keeps the chain check, so
the connection is still encrypted and the server still has to be one the bundle
vouches for.

## Example

[examples/users-store](examples/users-store) is a users store written for
next.jdbc and HoneySQL against MySQL, ported from the JVM. Its README lists what
the port changed: the connection pool, RETURNING, transactions and the update
count. `jolt example:users-store` runs its tests against both containers.

## Testing

```sh
jolt test       # unit tests, no database
jolt test:db    # starts MySQL 8 and MariaDB 11 in docker, runs the db tests, removes them
jolt example:users-store   # the same containers, for the users-store example's tests
```

`jolt db:up` and `jolt db:down` start and remove the two containers on their own.
`PHUTTAN_KEEP_DB=1 jolt test:db` leaves them running after the run. Docker picks
the host ports, so nothing binds a fixed port. The ports are written to
`target/test-db.edn`.

## Known gaps

- No server-side prepared statements. Parameters are escaped and inlined.
- A jolt-lang/time `DateTimeFormatter` pattern with an optional fraction, such as
  `[.SSSSSS]`, drops the first fraction digit when parsing
  ([burinc/jolt#66](https://github.com/burinc/jolt/issues/66), fixed in
  [jolt-lang/time#40](https://github.com/jolt-lang/time/pull/40)), and prints the
  brackets when formatting
  ([burinc/jolt#68](https://github.com/burinc/jolt/issues/68), fixed in
  [jolt-lang/time#42](https://github.com/jolt-lang/time/pull/42)). The
  burinc/time `develop` branch that phuttan pins carries both fixes, so code
  running alongside phuttan gets them now. phuttan doesn't depend on either one.
  It parses DATETIME text in ISO form, which reads any fraction width, so
  DATETIME(3) and DATETIME(6) both work.
- An UPDATE's count is the number of rows it changed, which is libmariadb's
  default. Connector/J counts the rows the WHERE matched, so an UPDATE that
  sets a column to the value it already has answers 0 here and 1 there.
- Through JDBC, errors are a `SQLException` with the message only, with no
  `errorCode` or `SQLState`.
- The clojure.jdbc conformance suite in jolt-lang/db is SQLite-only upstream, so
  it hasn't been run against MySQL.
- The `:mysql` driver registry lives on the fork's `develop` branch and hasn't been
  proposed to jolt-lang/db yet. It's described in
  [burinc/jolt#43](https://github.com/burinc/jolt/issues/43).

## License

phuttan is released under the [Eclipse Public License 2.0](LICENSE). It loads
libmariadb (LGPL-2.1 or later) at run time and doesn't bundle it.

## The name

phuttan (พุดตาน) is the Thai name for *Hibiscus mutabilis*, the Confederate
rose or cotton rose. A flower opens white in the morning, turns pink by
midday and is red by evening, so one shrub carries all three colours at once.

<p align="center"><img src="docs/images/phuttan-blanco.jpg" alt="Botanical plate of Hibiscus mutabilis, double-flowered form: a leafy stem with a large pink-red flower and, drawn below, a white one" width="240"></p>

*Hibiscus mutabilis* var. *flore pleno* from Francisco Manuel Blanco's *Flora de
Filipinas*, Gran edición, Atlas I (1880 to 1883). Public domain, via
[Wikimedia Commons](https://commons.wikimedia.org/wiki/File:Hibiscus_mutabilis_Blanco1.175-original.png).
The logo in `docs/images/logo.svg` was drawn for this project.
