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
            [phuttan.mysql :as mysql]))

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
