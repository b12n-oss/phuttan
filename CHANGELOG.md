# Changelog

## Unreleased

- jolt-lang/db comes from the `develop` branch of the fork burinc/db, pinned by
  sha, instead of a local checkout, so a fresh clone builds. `develop` is upstream
  `main` plus the driver registry and the isolation fix (jolt-lang/db#37).
- jolt-lang/time comes from the `develop` branch of the fork burinc/time, pinned
  by sha: upstream `main` plus the optional-section parse and format fixes
  (jolt-lang/time#40 and #42).
- Transaction isolation reaches the server. phuttan supplies the registry's
  `:set-isolation!` and `:get-isolation` hooks, so `with-transaction
  {:isolation ...}` and `setTransactionIsolation` set the session's level, and a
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
- `examples/users-store`: a next.jdbc and HoneySQL users store ported from the
  JVM (HikariCP and Connector/J), with `jolt example:users-store` running its
  tests against MySQL 8 and MariaDB 11.
- Tests: `jolt test` (39 tests, 328 assertions) and `jolt test:db` (40 tests, 350
  assertions against MySQL 8 and MariaDB 11 in docker).
- Licensed under EPL-2.0.
- Project started: name, README.
