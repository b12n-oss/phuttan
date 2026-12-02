# Connections

A connection is a map or a URI. This page lists what each accepts, what's refused, and what happens when you leave something out.

## URIs

The forms are `mysql://` and `mariadb://`, with an optional `jdbc:` in front:

```
mysql://user:password@host:port/dbname?read-only=true&ssl-ca=/path/ca.pem
```

Everything after the scheme is optional except the host. An IPv6 host goes in square brackets, as in `mysql://[::1]:3306/app`.

### Percent-encoding

The user and password are percent-encoded, which matters for `@`, `/`, `?`, `&`, `%` and `#`. A password of `p@ss/w?rd` is written like this:

```clojure
(jdbc/execute! "mysql://app:p%40ss%2Fw%3Frd@127.0.0.1:3306/app" ["select 1 as one"])
```

A `+` stays a plus, it isn't decoded to a space. A bad escape such as `%zz` is an error that names the field and nothing else.

A raw `@` after the host is refused instead of guessed at. If a password holds an unencoded `/` or `?`, the rest of it would be read as the path or query, so phuttan stops and tells you to percent-encode.

## Maps

The map form is what next.jdbc and clojure.jdbc pass around:

```clojure
{:dbtype "mysql" :host "127.0.0.1" :port 3306
 :dbname "app" :user "app" :password "secret"}
```

`:subprotocol` and `:vendor` work in place of `:dbtype`, and `:name` in place of `:dbname`. A `:subname` such as `"//host:3307/db"` is parsed like the part of a URI after the scheme, with explicit keys winning over it.

Keys phuttan doesn't know are ignored in a map, so `:useSSL false` does nothing there. In a URI they're an error, see below.

## Every option

| Map key | URI parameter | Meaning |
|---|---|---|
| `:dbtype`, `:subprotocol` or `:vendor` | the scheme | `mysql` or `mariadb`. Anything else is refused |
| `:host` | host | Default `127.0.0.1`. `localhost` makes libmariadb use a Unix socket instead of TCP |
| `:port` | port | Default 3306. Must be 1 to 65535 |
| `:dbname` or `:name` | path | Database to select |
| `:user` | `user` | |
| `:password` | `password` | |
| `:read-only` | `read-only` | `true` opens a read-only connection, see [Read-only mode](read-only.md) |
| `:ssl-ca` | `ssl-ca` | Path of a CA bundle |
| `:ssl-verify` | `ssl-verify` | `:full` (default), `:ca-only` or `:none`, see [TLS](tls.md) |
| `:connect-timeout` | `connect-timeout` | Seconds. Default 10 |
| `:read-timeout` | `read-timeout` | Seconds. Unset by default |
| `:write-timeout` | `write-timeout` | Seconds. Unset by default |

The three timeouts take a whole number of seconds above zero. Zero and negative values are refused. `:read-only` takes `true` or `false`, and in a URI the string `true` or `false`.

In a URI, `user` and `password` are also accepted as query parameters, in case you'd rather not put them in the authority.

### Unknown URI parameters

Parameters Connector/J takes, like `useSSL` or `serverTimezone`, are refused in a URI, and so is any other unknown one. The error lists the accepted ones without echoing what you sent, since a bad key can be the tail of a password that was never encoded:

```
Unknown connection parameter; accepted: user, password, read-only, ssl-ca, ssl-verify, connect-timeout, read-timeout, write-timeout
```

## localhost and 127.0.0.1

These aren't the same to libmariadb. `127.0.0.1` is TCP on the port you gave. `localhost` is a Unix socket, at whatever path libmariadb was built to use, and the port is ignored. A server running in docker with a published port usually has no socket on the host, so `localhost` fails with an error like "Can't connect to local server through socket". Say `127.0.0.1` when you mean TCP.

## Timeouts

`:connect-timeout` defaults to 10 seconds. The read and write timeouts are unset unless you ask, which means a server that stops answering blocks a query forever. Set `:read-timeout` for anything that talks over a network you don't control:

```clojure
(jdbc/execute! (assoc ds :read-timeout 30 :write-timeout 30)
               ["select count(*) as n from pets"])
```

When a read times out the query fails with `MySQL error 2013 (HY000) ... Lost connection to server during query`. Treat that connection as lost and open a new one.

## What errors say

Connect errors name the user, host, port and database, never the password or the URI. Through JDBC an error is a `java.sql.SQLException`. When the server or libmariadb raised it, `getErrorCode` answers MySQL's error number and `getSQLState` its SQLSTATE, so a duplicate key is 1062 and `"23000"`, as with Connector/J. A batch failure is a `BatchUpdateException` with the same two values. Errors phuttan raises itself, such as a read-only refusal or a bad connection option, have no code, so those answer 0 and nil. Server errors also put the number and SQLSTATE in the message:

```
MySQL error 1146 (42S02) on 127.0.0.1:3306: Table 'app.nope' doesn't exist
```
