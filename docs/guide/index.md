# phuttan Guide

phuttan is a MySQL and MariaDB driver for [Jolt](https://github.com/jolt-lang/jolt), Clojure on Chez Scheme. It binds libmariadb through `jolt.ffi`, so code written for next.jdbc and MySQL runs without a JVM or a JDBC driver. Require `phuttan.jdbc` once, and `mysql://` and `mariadb://` URIs work with next.jdbc, clojure.jdbc and `java.sql.DriverManager`.

```clojure
(require '[phuttan.jdbc]
         '[next.jdbc :as jdbc])

(jdbc/execute! "mysql://app:secret@127.0.0.1:3306/app" ["select 1 as one"])
;; => [{:one 1}]
```

This guide is published at [b12n-oss.github.io/phuttan](https://b12n-oss.github.io/phuttan/). In a checkout, `jolt site:serve` builds and serves the same pages locally.

## How to read this guide

Start with Getting started if you haven't connected yet, since it covers the library you need to install and the first query. After that the pages stand on their own, so jump to whichever matches what you're doing. Architecture and Contributing are for people who want to change phuttan itself.

## Guide map

| Page | What you'll learn |
|---|---|
| [Getting started](getting-started.md) | Installing libmariadb, the `deps.edn` coordinates, and a first query |
| [Connections](connections.md) | URI and map specs, every option, percent-encoding, defaults and timeouts |
| [Read-only mode](read-only.md) | The two layers that refuse writes, what the allowlist accepts, and how to open Aurora safely |
| [TLS](tls.md) | The three `:ssl-verify` modes and an Aurora setup with the RDS bundle |
| [Types and keys](types-and-keys.md) | How MySQL types map to Jolt values, generated keys, and where phuttan differs from Connector/J |
| [Architecture](architecture.md) | The namespaces, how a statement travels to libmariadb, and why the text protocol |
| [Contributing](contributing.md) | Running the tests against docker, the metrics report, the docs site and the PR process |

## Find your scenario

| Scenario | Pages to read |
|---|---|
| "I want to try this out" | Getting started |
| "My password has an @ in it" | Connections |
| "A query hangs when the network drops" | Connections (timeouts) |
| "I need a connection that can't write" | Read-only mode |
| "I'm connecting to Aurora or RDS" | Read-only mode, TLS |
| "The server's certificate doesn't match its hostname" | TLS |
| "A column comes back as a string, or as bytes" | Types and keys |
| "I want to understand how it works" | Architecture |
| "I want to contribute a change" | Contributing |
