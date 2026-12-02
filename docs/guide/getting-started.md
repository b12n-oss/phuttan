# Getting started

What you'll have at the end of this page:

- libmariadb installed, so phuttan can load it
- phuttan and the jolt-lang/db dependency in your `deps.edn`
- a first next.jdbc query against a MySQL or MariaDB server

Run `jolt tasks` to see every available command.

## Install libmariadb

phuttan needs libmariadb, the C client library from `mariadb-connector-c`. On macOS:

```sh
brew install mariadb-connector-c
```

On macOS it looks in the Homebrew prefixes first (`/opt/homebrew` and `/usr/local`) and then falls back to the system loader. On other systems it tries `libmariadb.so.3` and then `libmariadb.so`, so install your distribution's `mariadb-connector-c` package. Two environment variables change the search:

- `PHUTTAN_LIBMARIADB` is the full path of the library. When it's set and fails to load, phuttan stops there and doesn't try the other places.
- `PHUTTAN_PLUGIN_DIR` is the directory libmariadb loads its authentication plugins from, such as `caching_sha2_password`. When a plugin can't be loaded, the connect error names the directory it looked in. Plugins stay loaded for the life of the process.

The library loads on the first connection, not when you require the namespace, so a missing libmariadb shows up as an error from the first `get-connection` or `execute!`, with the paths it tried.

## Add the dependency

The driver plugs into the driver registry that jolt-lang/db has had since v0.5.1. phuttan's `deps.edn` pins jolt-lang/db v0.5.2 and jolt-lang/time v0.0.20, so a project that depends on phuttan gets the right jolt-lang/db and jolt-lang/time without listing them. (v0.1.1 pins jolt-lang/db v0.5.1, which has no error codes on `SQLException`.)

```clojure
{:deps {io.github.b12n-oss/phuttan
        {:git/url "https://github.com/b12n-oss/phuttan.git"
         :git/tag "v0.1.1"
         :git/sha "28a8c6497f4062588f6ec24377b25d6e44536233"}}}
```

To work against a phuttan checkout, such as while you change phuttan itself, point at the directory instead:

```clojure
{:deps {io.github.b12n-oss/phuttan {:local/root "/path/to/phuttan"}}}
```

phuttan needs Jolt 0.8.32 or later (`:jolt/min-version` in its `deps.edn`). clojure.jdbc's `fetch` on DATE, DATETIME and TIME columns needs a Jolt with [jolt-lang/jolt#1987](https://github.com/jolt-lang/jolt/pull/1987), which isn't released yet: build Jolt from jolt-lang/jolt main at `379575462` or later. On 0.8.32 those columns make `fetch` throw. next.jdbc doesn't need it.

## Your first query

Require `phuttan.jdbc` before the first connection. It registers the driver and loads `db.jdbc` for you. Without it, a `mysql://` URI is refused with "no driver registered for mysql:".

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

clojure.jdbc and `java.sql.DriverManager` work too. `DriverManager/getConnection` ignores its Properties argument, so put the credentials and options in the URL.

If you don't have a server handy, `jolt db:up` in a phuttan checkout starts a throwaway MySQL 8 and MariaDB 11 in docker. The Contributing page covers it, and the ports it picked are in `target/test-db.edn`.

## Two things to know up front

phuttan runs the text protocol and writes parameters into the SQL itself, escaped by libmariadb. It doesn't use server-side prepared statements. Server error text can quote the SQL with the parameters in it, so don't log it where the values matter.

Don't change the character set with `SET NAMES`. The connection is utf8mb4 and the escaping assumes it.

## Where next

Connections covers every option. If the database holds anything you care about, read Read-only mode before pointing a script at it.
