# Changelog

## Unreleased

- phuttan no longer extends clojure.jdbc's `ISQLResultSetReadColumn` to
  `LocalDate`, `LocalDateTime` and `LocalTime`, because Jolt now dispatches
  clojure.jdbc's own `Object` extension for java.time values
  ([jolt-lang/jolt#1987](https://github.com/jolt-lang/jolt/pull/1987)). That
  isn't in a Jolt release yet, so clojure.jdbc's `fetch` on DATE, DATETIME and
  TIME needs Jolt built from main at `379575462` or later, and CI builds that
  commit. On 0.8.32 `fetch` throws on those columns. `:jolt/min-version` moves
  to the first release with the fix.
- `SQLException` and `BatchUpdateException` answer MySQL's error number from
  `getErrorCode` and the SQLSTATE from `getSQLState`, so a duplicate key is 1062
  and `"23000"`, as with Connector/J. They used to answer 0 and nil, and code had
  to read the message. jolt-lang/db is pinned to v0.5.2, which carries the
  codes through its `java.sql` shim.
- The four type and mode defaults from 0.1.0 are settled and stay as they are
  for 1.0: TINYINT(1) reads as a boolean, DATETIME and TIMESTAMP read as
  `LocalDateTime`, a zero date comes back as a string, and a read-only
  connection accepts transaction statements. The types guide gives the reasons.
  A new test runs clojure.jdbc's nested `atomic` on a read-only connection,
  which sends BEGIN, COMMIT and the savepoint statements.

## 0.1.1 (2026-12-02)

- `:ssl-verify :full`, the default, now requires TLS and checks the server's
  certificate on every libmariadb build. phuttan used to rely on the library's
  defaults, and Ubuntu 26.04's `libmariadb3` ships with both off, so 0.1.0
  there connected in plain text, or accepted a certificate from any CA.
- `:ssl-verify :ca-only` is refused before connecting when libmariadb doesn't
  export `ma_pvio_tls_verify_server_cert`, as Ubuntu 26.04's doesn't. It used to
  fail partway through the handshake with "Lost connection to server".
- The tests run in CI on every push to `main` and every pull request:
  `jolt test`, `jolt test:db` and the users-store example, against Ubuntu's
  `libmariadb3`.

## 0.1.0 (2026-12-02)

- jolt-lang/db is pinned to the v0.5.1 release and jolt-lang/time to v0.0.20,
  both by tag and sha. v0.5.1 has the driver registry, the isolation hooks and
  the isolation fix (jolt-lang/db#37, #41), and v0.0.20 has the optional-section
  parse and format fixes (jolt-lang/time#40, #42). Neither needs a fork any more.
- The transaction isolation level now reaches the server. phuttan supplies the
  registry's `:set-isolation!` and `:get-isolation` hooks, so `with-transaction
  {:isolation ...}` and `setTransactionIsolation` set the session's level. A
  level set right after BEGIN applies to that transaction.
- MySQL and MariaDB driver over libmariadb's text protocol, registered with
  jolt-lang/db's driver registry by requiring `phuttan.jdbc`. next.jdbc,
  clojure.jdbc and `java.sql.DriverManager` accept `mysql:` and `mariadb:` URIs
  and `{:dbtype "mysql"}` maps.
- Connection specs from a URI or a map: user, password, host, port, database,
  `:read-only`, `:ssl-ca`, `:ssl-verify` and connect, read and write timeouts.
  Unknown parameters, including Connector/J's, are refused without echoing them.
- Result types: TINYINT(1) as boolean, DECIMAL as BigDecimal, BIGINT UNSIGNED as
  bigint past the Long range, `java.time` values for DATE, DATETIME and TIME, and
  strings for zero dates and out-of-range TIME values.
- Generated keys as `{:GENERATED_KEY n}` from `insert_id`.
- Read-only connections: a `READ ONLY` server session read back after the open,
  plus a client allowlist on every statement. EXPLAIN and DESCRIBE operands are
  checked, and a read-only open is refused under `ANSI_QUOTES`.
- The extra result sets of a CALL are read and discarded.
- TLS modes `:full`, `:ca-only` and `:none`, and Aurora guidance.
- An UPDATE counts the rows it matched, as Connector/J does, rather than only
  the rows whose values changed. phuttan connects with libmariadb's
  `CLIENT_FOUND_ROWS` to get that.
- clojure.jdbc's `jdbc.core/fetch` reads DATE, DATETIME and TIME columns.
  `phuttan.jdbc` extends `ISQLResultSetReadColumn` to the three `java.time`
  types phuttan returns, because jolt doesn't dispatch clojure.jdbc's `Object`
  extension for them (burinc/jolt#71). next.jdbc wasn't affected.
- `examples/users-store`, a next.jdbc and HoneySQL users store ported from the
  JVM, where it ran on HikariCP and Connector/J. `jolt example:users-store` runs
  its tests against MySQL 8 and MariaDB 11.
- Tests: `jolt test` (39 tests, 328 assertions) and `jolt test:db` (41 tests, 372
  assertions against MySQL 8 and MariaDB 11 in docker).
- Licensed under EPL-2.0.
- Project started: name, README.
