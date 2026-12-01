(ns phuttan.jdbc
  "Registers phuttan's MySQL and MariaDB driver with jolt-lang/db's driver
  registry. Require this once, before opening a MySQL connection, and
  next.jdbc, clojure.jdbc and java.sql.DriverManager take mysql: and mariadb:
  URIs and {:dbtype \"mysql\"} maps.

  It also loads db.jdbc. Without it, clojure.jdbc's map-spec path goes through
  DriverManager, which ignores the properties, so credentials and :read-only
  would be dropped."
  (:require [db.jdbc]
            [db.jdbc-shim :as shim]
            [jdbc.proto]
            [phuttan.mysql :as mysql]))

;; clojure.jdbc's fetch reads every value through ISQLResultSetReadColumn,
;; which it extends to Object only, and jolt doesn't dispatch an Object
;; extension for java.time values (burinc/jolt#71). These are the java.time
;; types phuttan returns, passed through as they are.
(extend-protocol jdbc.proto/ISQLResultSetReadColumn
  java.time.LocalDate
  (from-sql-type [this _conn _metadata _i] this)
  java.time.LocalDateTime
  (from-sql-type [this _conn _metadata _i] this)
  java.time.LocalTime
  (from-sql-type [this _conn _metadata _i] this))

(shim/register-driver!
 :mysql
 {:uri-prefixes  ["mysql:" "mariadb:"]
  :vendor-names  #{"mysql" "mariadb"}
  :class-names   ["com.mysql.cj.jdbc.Driver" "com.mysql.jdbc.Driver" "org.mariadb.jdbc.Driver"]
  :connect       mysql/connect
  :close         mysql/close
  :query-raw     mysql/query-raw
  :update        mysql/update!
  :execute-any   mysql/execute-any
  :execute-batch mysql/execute-batch
  :max-params    mysql/max-params
  :product-name  "MySQL"
  ;; REPEATABLE READ, InnoDB's default on both servers
  :isolation     4
  ;; generated keys come from mysql_insert_id, not RETURNING
  :returning?    false
  :read-only?    mysql/read-only?
  :set-read-only! mysql/set-read-only!
  :set-isolation! mysql/set-isolation!
  :get-isolation  mysql/get-isolation})
