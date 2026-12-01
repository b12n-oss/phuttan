(ns phuttan.read-only-db-test
  "Read-only mode against both throwaway servers."
  (:require [clojure.test :refer [deftest is testing]]
            [phuttan.db-fixture :as fx]
            [phuttan.ffi :as f]
            [phuttan.mysql :as m]))

(deftest read-only-connection
  (doseq [s fx/servers]
    (testing (name s)
      (let [w (m/connect (fx/spec s))]
        (m/execute-any w "create table if not exists pt_ro (a int)" [])
        (m/close w))
      (let [h (m/connect (fx/spec s :read-only true))
            refused (fn [sql] (:phuttan/refused
                               (ex-data (try (m/execute-any h sql []) nil
                                             (catch clojure.lang.ExceptionInfo e e)))))]
        (try
          (is (true? (m/read-only? h)))
          (is (= [] (:rows (m/execute-any h "select * from pt_ro" []))))
          (is (= "INSERT" (refused "insert into pt_ro values (1)")))
          (is (= "SET" (refused "SET SESSION TRANSACTION READ WRITE")))
          ;; the server layer, reached past the client check through the raw binding
          (let [mp (#'m/mysql-ptr h)
                bs (.getBytes "insert into pt_ro values (1)" "UTF-8")]
            (f/with-c-strings [bs]
              (fn [p] (f/mysql_real_query mp p (alength bs))))
            (is (= 1792 (f/mysql_errno mp)))
            (is (= "25006" (f/mysql_sqlstate mp))))
          (doseq [sql ["BEGIN" "SAVEPOINT s1" "ROLLBACK TO SAVEPOINT s1" "COMMIT"]]
            (is (map? (m/execute-any h sql [])) sql))
          (is (nil? (m/set-read-only! h true)))
          (is (thrown? clojure.lang.ExceptionInfo (m/set-read-only! h false)))
          (finally (m/close h)))))))

(deftest writable-connection-toggles-the-client-check
  (doseq [s fx/servers]
    (let [h (m/connect (fx/spec s))]
      (try
        (m/execute-any h "create table if not exists pt_ro (a int)" [])
        (is (false? (m/read-only? h)))
        (m/set-read-only! h true)
        (is (thrown? clojure.lang.ExceptionInfo (m/execute-any h "insert into pt_ro values (2)" [])))
        (m/set-read-only! h false)
        (is (= 1 (:count (m/execute-any h "insert into pt_ro values (2)" []))))
        (finally (m/execute-any h "drop table pt_ro" []) (m/close h))))))
