# Read-only mode

Open a connection with `:read-only true` and phuttan refuses anything that could write. Two independent checks do the work, so a mistake in one doesn't open the door.

```clojure
(with-open [c (jdbc/get-connection (assoc ds :read-only true))]
  (jdbc/execute! c ["select count(*) as n from pets"])  ;; => [{:n 3}]
  (jdbc/execute! c ["delete from pets"]))
;; throws java.sql.SQLException:
;; read-only connection: refused a DELETE statement
```

In a URI it's `?read-only=true`.

## The two layers

1. **The server session.** phuttan runs `SET SESSION TRANSACTION READ ONLY` and reads `@@session.transaction_read_only` back. If it isn't 1, the open fails and the connection is closed. That variable exists from MySQL 5.7.20 and MariaDB 11.1, so older MariaDB can't open read-only.
2. **A client-side allowlist.** Every statement is checked before it goes out, and anything not on the list is refused without reaching the server.

The server layer holds even for a statement the client check let through. The client layer fails earlier and with a clearer message, and it covers what the session setting can't, such as a `SET` that would switch the session back to read-write.

## What the allowlist accepts

| Statement | Accepted |
|---|---|
| `SELECT`, `SHOW`, `DESCRIBE`, `DESC`, `EXPLAIN` | yes |
| `WITH ... SELECT` | yes, when the CTE list is well formed and ends in a `SELECT` |
| `BEGIN`, `START TRANSACTION`, `COMMIT`, `ROLLBACK`, `SAVEPOINT` (and `RELEASE SAVEPOINT`, `ROLLBACK TO`) | yes |
| `SELECT ... INTO @var` | yes |
| `INSERT`, `UPDATE`, `DELETE`, `SET`, `CALL`, `LOAD`, DDL and anything else | refused |
| `INTO OUTFILE`, `INTO DUMPFILE` | refused |
| executable comments (`/*! ... */`) | refused |
| more than one statement | refused |
| an unterminated string, identifier or comment | refused |

`START TRANSACTION` takes only the `READ ONLY`, `WITH CONSISTENT SNAPSHOT` and comma-separated forms.

`EXPLAIN`, `DESCRIBE` and `DESC` take an inner statement, which gets checked itself, or a table name (`t` or `db.t`) with at most one column. `EXPLAIN FOR CONNECTION n` and `EXPLAIN FOR SCHEMA s <statement>` pass as well. A bare `EXPLAIN` and any other form are refused, because an unknown form might carry a statement the check never sees.

The check is a deny-by-default scan of the first keyword, not a SQL parser. A refusal names the keyword and never the SQL, so a refused statement with a literal password in it doesn't end up in a log.

## Other behaviour on a read-only connection

- `setReadOnly(false)` on a read-only connection throws.
- Auto-reconnect is switched off on every connection, so a dropped link can't quietly start a fresh session that is writable.
- A read-only open is refused when the server's `sql_mode` includes `ANSI_QUOTES`. Under that mode a double-quoted string is an identifier, so a backslash inside it isn't an escape, and the client check can no longer tell where a string ends.

## with-transaction

`with-transaction {:read-only true}` on a connection opened writable gets the client check only. The server session stays as it was, and the connection goes back to writable when the transaction ends:

```clojure
(with-open [c (jdbc/get-connection ds)]
  (jdbc/with-transaction [tx c {:read-only true}]
    (jdbc/execute! tx ["select count(*) as n from pets"])
    (jdbc/execute! tx ["delete from pets"]))   ;; refused by the client check
  (sql/insert! c :pets {:name "after"}))        ;; fine, the connection is writable again
```

If you need the server to refuse writes as well, open the connection with `:read-only true`.

## Aurora

Always open Aurora MySQL with `:read-only true`. The driver doesn't special-case Aurora, so this is a habit and not a setting it enforces, but it's a cheap one. An Aurora cluster is usually shared and holds data other people rely on, and a script that only needs to read shouldn't be able to do anything else, even by accident. With both layers on, a typo or a pasted statement fails at the client with a message, and a statement that slips past the client still fails on the server.

The [TLS page](tls.md) has the full Aurora connection map, including the RDS certificate bundle.

## It's a safety net, not a boundary

The allowlist guards against mistakes. It doesn't replace database permissions, so give the database user only the grants it needs as well.
