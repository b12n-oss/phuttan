# Types and keys

Results come back as ordinary Jolt values. This page has the type table, what to expect from odd values, how generated keys work, and where phuttan differs from MySQL Connector/J.

## The type table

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

SQL NULL is `nil`. A string column with the binary character set (a BINARY, VARBINARY or BLOB column) is bytes, and every other one is a UTF-8 string. JSON comes back as the server's text, so parse it yourself with whatever JSON library you use. A BIGINT UNSIGNED that fits in a Long is a Long, and one past it is a bigint:

```clojure
(jdbc/execute! ds ["select cast(18446744073709551615 as unsigned) as big, 7 as n"])
;; => [{:big 18446744073709551615N, :n 7}]
```

## Values that don't fit

A zero date such as `0000-00-00`, a date that doesn't exist (`2026-02-30`, which MySQL can send under `ALLOW_INVALID_DATES`), and a TIME that's negative or 24 hours or longer all come back as the string the server sent. One odd cell doesn't fail the row, but your code has to cope with a string where it expected a `LocalDate` when the table can hold such values.

DATETIME text is parsed in ISO form, which reads any fraction width, so DATETIME(3) and DATETIME(6) both work.

## Parameters going the other way

Parameters are written into the SQL as literals:

| Parameter | Sent as |
|---|---|
| `nil` | `NULL` |
| `true`, `false` | `1`, `0` |
| string | a quoted literal, escaped by libmariadb |
| keyword | its name without the namespace, as a string |
| integer, BigDecimal | the number, with a BigDecimal as plain text and no exponent |
| double or float | the number. NaN and infinity are refused |
| bytes | a hex literal such as `X'0A0B'` |
| `LocalDate`, `LocalDateTime`, `LocalTime` | a quoted ISO-like literal, with a fraction only when the value has one |
| `Instant` | its UTC wall-clock time as a DATETIME literal |

Any other class is an error that names the class. A count mismatch between `?` placeholders and parameters is an error too, and a `?` inside a string, a backtick identifier or a comment isn't counted as a placeholder.

An `Instant` is sent without a zone, so whether a TIMESTAMP column reads back as the same instant depends on the session `time_zone`. Where it matters, use a `LocalDateTime` that you've converted yourself.

## Generated keys

An INSERT answers `{:GENERATED_KEY n}`, where `n` is libmariadb's `insert_id`, the first id the statement generated:

```clojure
(sql/insert! ds :pets {:name "Mali"})               ;; => {:GENERATED_KEY 1}
(sql/insert-multi! ds :pets [:name] [["a"] ["b"]])  ;; => [{:GENERATED_KEY 2}]
```

A multi-row INSERT gives the first id only, and `insert-multi!` returns one key per statement or chunk, where Connector/J returns one per row. If you need every id, select them back by a value you know, or insert one row at a time. Through clojure.jdbc the label is lower case, `:generated_key`.

## Differences from Connector/J

| Area | Connector/J | phuttan |
|---|---|---|
| BIT(1) | boolean | bytes |
| Generated keys from a multi-row INSERT | one per row | the first id, one result per statement or chunk |
| Prepared statements | server-side, optionally | none. Parameters are escaped and inlined |
| Connection parameters | `useSSL`, `serverTimezone` and many more | a short fixed list, and unknown URI parameters are refused |
| UPDATE count | rows matched | rows changed, so an UPDATE to the same value counts 0 |
| Errors through JDBC | `errorCode` and `SQLState` | `SQLException` with the message only |
| Transaction isolation | sent to the server | sent to the server; a level set after a statement in a transaction starts with the next one |

## Transaction isolation

`with-transaction {:isolation ...}`, clojure.jdbc's `:isolation-level` and `setTransactionIsolation` send the level to the server as the session's level, and `getTransactionIsolation` reads `@@transaction_isolation` back, or `@@tx_isolation` on MariaDB before 11.1, which doesn't have the newer name. MySQL fixes a transaction's level when it begins, and the shim has already sent BEGIN by the time clojure.jdbc sets the level. So while nothing else has run in that transaction, phuttan commits it empty and begins it again at the new level. Once a statement has run, the work stays in the transaction and the level starts with the next one, as with Connector/J. Only JDBC's four levels (1, 2, 4 and 8) are accepted. A read-only connection accepts a level as well, and its session stays read-only.

## Known gaps

- No server-side prepared statements. Parameters are escaped and inlined.
- A jolt-lang/time `DateTimeFormatter` pattern with an optional fraction, such as `[.SSSSSS]`, drops the first fraction digit when parsing ([burinc/jolt#66](https://github.com/burinc/jolt/issues/66), fixed in [jolt-lang/time#40](https://github.com/jolt-lang/time/pull/40)), and prints the brackets when formatting ([burinc/jolt#68](https://github.com/burinc/jolt/issues/68), fixed in [jolt-lang/time#42](https://github.com/jolt-lang/time/pull/42)). The burinc/time `develop` branch that phuttan pins carries both fixes, so code running alongside phuttan gets them now. phuttan doesn't depend on either one. It parses DATETIME text in ISO form, which reads any fraction width, so DATETIME(3) and DATETIME(6) both work.
- Through JDBC, errors are a `SQLException` with the message only, with no `errorCode` or `SQLState`.
- The clojure.jdbc conformance suite in jolt-lang/db is SQLite-only upstream, so it hasn't been run against MySQL.
- The `:mysql` driver registry lives on the fork's `develop` branch and hasn't been proposed to jolt-lang/db yet. It's described in [burinc/jolt#43](https://github.com/burinc/jolt/issues/43).
