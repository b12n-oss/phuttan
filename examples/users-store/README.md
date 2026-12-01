# users-store

A small users store written for next.jdbc and HoneySQL against MySQL. It used
to run on the JVM with HikariCP and MySQL Connector/J, and now runs on Jolt
through phuttan. `src/users_store/db.clj` keeps the original's functions and
queries, apart from the changes below.

## Run the tests

From phuttan's root:

```sh
jolt example:users-store
```

That starts phuttan's throwaway MySQL 8 and MariaDB 11 containers, runs
`test/users_store/db_test.clj` against both, and removes them. It needs Docker
and libmariadb, like phuttan's own `jolt test:db`.

## What the port changed

The pool went first. `create-datasource` built a HikariCP pool, and now it
calls `next.jdbc/get-datasource` with the same config map, which opens a
connection per call. `:maximum-pool-size` is still accepted and ignored, so the
JVM config loads unchanged.

MySQL has no RETURNING, so the HoneySQL maps lose `:returning`.
`create-user!` asks for `:return-keys`, gets the new id back as
`{:GENERATED_KEY n}`, then reads the row for `:id`, `:email` and `:created_at`.
`update-user!` reads the row after updating it and returns nil when there's no
such user, looking it up by the new `:id` if the update changed it. Both of
those write and then read, so they run inside `with-transaction`. The Hikari
pool had autocommit off, which put every call in a transaction. The other calls
here run in autocommit mode.

Results come back in a different shape. On Jolt, next.jdbc always returns
unqualified, lower-cased keys, and `rs/as-unqualified-lower-maps` is only a
marker. On the JVM, `create-user!` and `update-user!` used the default builder
and returned `:users/id`-style keys. Here you get `:id`, `:email`,
`:created_at` and so on. TIMESTAMP and DATETIME columns read as
`java.time.LocalDateTime`, where Connector/J gives `java.sql.Timestamp`.

The HoneySQL maps and the `execute!` and `execute-one!` calls didn't change.
HoneySQL 2.7.1350 loads on Jolt as it is, since it only needs
`java.util.Locale`, and phuttan brings jolt-lang/time, which supplies it.
