(ns phuttan.jdbc-test
  (:require [clojure.test :refer [deftest is]]
            [phuttan.jdbc]))

;; Run alone (jolt test phuttan.jdbc-test) so nothing else has loaded db.jdbc.
;; Without it clojure.jdbc's map-spec path goes through DriverManager, which
;; ignores the properties, so credentials and :read-only would be dropped.
(deftest requiring-phuttan-jdbc-loads-db-jdbc
  (is (some? (find-ns 'db.jdbc))))
