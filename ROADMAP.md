# Roadmap

What's planned after 0.1.0, roughly in the order it'll happen. Shipped work
moves to the CHANGELOG.

## Next

- Nothing is queued. The items under Later are next.

## Later

- **clojure.jdbc's conformance suite on MySQL.** jolt-lang/db runs it against
  SQLite only. Running it against MySQL and MariaDB needs its SQL made
  portable, which is a contribution to jolt-lang/db.
- **Drop the clojure.jdbc java.time workaround** once a Jolt release dispatches
  protocols extended to `Object` on `java.time` values
  ([jolt-lang/jolt#1986](https://github.com/jolt-lang/jolt/issues/1986)), and
  raise `:jolt/min-version` to that release.

## Not planned

- Server-side prepared statements (`MYSQL_BIND`). Parameters are escaped and
  inlined. This gets another look if someone needs binary parameters or
  statement caching.
- Connection pooling. jolt-lang/db's datasource opens a connection each time
  on purpose, and pooling belongs there if anywhere.
- The X DevAPI, libmariadb's async calls, and Windows.
