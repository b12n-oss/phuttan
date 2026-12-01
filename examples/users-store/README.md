# users-store

A small users store written for next.jdbc and HoneySQL against MySQL, ported
from the JVM to Jolt. On the JVM it ran on HikariCP and MySQL Connector/J. Here
it runs on phuttan, and `src/users_store/db.clj` keeps the original's functions
and queries apart from the changes listed below.

## Run the tests

From phuttan's root:

```sh
jolt example:users-store
```

That starts phuttan's throwaway MySQL 8 and MariaDB 11 containers, runs
`test/users_store/db_test.clj` against both, and removes them. It needs Docker
and libmariadb, like phuttan's own `jolt test:db`.

## What the port changed

- **The pool.** `create-datasource` built a HikariCP pool. It now calls
  `next.jdbc/get-datasource` with the same config map, which opens a
  connection per call. `:maximum-pool-size` is accepted and ignored, so the JVM
  config still loads.
- **No RETURNING.** MySQL doesn't have it, so the HoneySQL maps drop
  `:returning`. `create-user!` asks for `:return-keys`, gets the new id as
  `{:GENERATED_KEY n}`, and reads the row back for `:id`, `:email` and
  `:created_at`. `update-user!` reads the row back after the update, and
  answers nil when there's no such user.
- **Transactions.** The Hikari pool had autocommit off, so each call ran in a
  transaction. Here `create-user!` and `update-user!`, which write and then
  read, use `with-transaction`. The other calls run in autocommit mode.
- **The update count.** `update-user!` doesn't use the count to tell whether
  the user exists. libmariadb counts only rows whose values changed, so an
  update that sets a name to the name it already has answers 0. Connector/J
  counts the rows matched and would answer 1.
- **Result shapes.** On Jolt, next.jdbc always answers unqualified, lower-cased
  keys, and `rs/as-unqualified-lower-maps` is kept only as a marker. The JVM
  `create-user!` and `update-user!` used the default builder and answered
  `:users/id`-style keys. Here they answer `:id`, `:email`, `:created_at` and so
  on. TIMESTAMP and DATETIME columns read as `java.time.LocalDateTime`, where
  Connector/J gives `java.sql.Timestamp`.

Everything else, the HoneySQL maps and the `execute!`/`execute-one!` calls, is
the same code. HoneySQL 2.7.1350 loads on
Jolt as is, because phuttan brings jolt-lang/time, which supplies the
`java.util.Locale` HoneySQL needs.
