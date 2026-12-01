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

(defn- refused-kw [thunk]
  (:phuttan/refused (ex-data (try (thunk) nil (catch clojure.lang.ExceptionInfo e e)))))

(deftest read-only-refuses-every-sending-path
  (doseq [s fx/servers]
    (testing (name s)
      (let [w (m/connect (fx/spec s))]
        (try
          (m/execute-any w "create table if not exists pt_ro (a int)" [])
          (m/execute-any w "delete from pt_ro" [])
          (let [h (m/connect (fx/spec s :read-only true))]
            (try
              (is (= "INSERT" (refused-kw #(m/update! h "insert into pt_ro values (5)" []))))
              (is (= "INSERT" (refused-kw #(m/execute-batch h "insert into pt_ro (a) values (?)" [[6] [7]]))))
              (is (= [[1]] (:rows (m/query-raw h "select 1" []))))
              (finally (m/close h))))
          (is (= [[0]] (:rows (m/query-raw w "select count(*) from pt_ro where a in (5,6,7)" []))))
          (finally (m/execute-any w "drop table if exists pt_ro" []) (m/close w)))))))

(deftest verify-read-only-closes-and-throws-unless-one
  (doseq [s fx/servers]
    (testing (name s)
      (doseq [v [0 "1" nil 2]]
        (let [h (m/connect (fx/spec s))
              e (try (#'m/verify-read-only! h v) nil
                     (catch clojure.lang.ExceptionInfo e e))]
          (try
            (is (some? e) (pr-str v))
            (is (re-find #"did not accept a read-only session" (str (ex-message e))))
            (is (true? (#'m/get* h :closed)))
            (finally (m/close h)))))
      (let [h (m/connect (fx/spec s))]
        (try (is (nil? (#'m/verify-read-only! h 1)))
             (is (false? (#'m/get* h :closed)))
             (finally (m/close h)))))))

(deftest read-only-connect-refuses-ansi-quotes
  (doseq [s fx/servers]
    (testing (name s)
      (let [w (m/connect (fx/spec s))
            orig (first (first (:rows (m/execute-any w "SELECT @@global.sql_mode" []))))]
        (try
          (m/execute-any w "SET GLOBAL sql_mode = ?" [(str orig (when (seq orig) ",") "ANSI_QUOTES")])
          (let [e (try (m/connect (fx/spec s :read-only true)) nil
                       (catch clojure.lang.ExceptionInfo e e))]
            (is (some? e))
            (is (= "read-only connections need a sql_mode without ANSI_QUOTES" (some-> e ex-message))))
          ;; a writable connection still opens, since only read-only is at risk
          (let [h (m/connect (fx/spec s))]
            (m/close h))
          (finally
            (try (m/execute-any w "SET GLOBAL sql_mode = ?" [orig])
                 (finally (m/close w)))))
        (let [h (m/connect (fx/spec s :read-only true))]
          (m/close h))))))

