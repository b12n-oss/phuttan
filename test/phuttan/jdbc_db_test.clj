(ns phuttan.jdbc-db-test
  "next.jdbc, next.jdbc.sql, clojure.jdbc and DriverManager over phuttan,
  against both throwaway servers."
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [db.jdbc]
            [jdbc.core :as jc]
            [jdbc.proto]
            [next.jdbc :as nj]
            [next.jdbc.sql :as sql]
            [phuttan.db-fixture :as fx]
            [phuttan.jdbc]))

(defn- uri [s]
  (str "mysql://root:" (:password (fx/config)) "@127.0.0.1:" (get-in (fx/config) [s :port]) "/phuttan"))

(defn- reset-table! [s]
  (let [ds (fx/spec s)]
    (nj/execute! ds ["create table if not exists pt_j (id int auto_increment primary key, name varchar(40))"])
    (nj/execute! ds ["truncate table pt_j"])
    ds))

(defn- names [ds] (mapv :name (sql/find-by-keys ds :pt_j :all {:order-by [:id]})))

(deftest next-jdbc-basics
  (doseq [s fx/servers]
    (testing (name s)
      (is (= [{:one 1}] (nj/execute! (fx/spec s) ["select 1 as one"])))
      (is (= [{:one 1}] (nj/execute! (uri s) ["select 1 as one"]))))))

(deftest next-jdbc-sql-helpers
  (doseq [s fx/servers]
    (testing (name s)
      (let [ds (reset-table! s)]
        (is (= {:GENERATED_KEY 1} (sql/insert! ds :pt_j {:name "ada"})))
        (is (= {:next.jdbc/update-count 1} (sql/insert! ds :pt_j {:name "x"} {:return-keys false})))
        (is (= {:GENERATED_KEY 3}
               (nj/execute-one! ds ["insert into pt_j (name) values (?)" "bo"] {:return-keys true})))
        (is (= [{:GENERATED_KEY 4}] (sql/insert-multi! ds :pt_j [:name] [["c"] ["d"]])))
        (is (= [1 1] (nj/execute-batch! ds "insert into pt_j (name) values (?)" [["e"] ["f"]] {})))
        (is (= [5 6 7] (mapv :id (sql/find-by-keys ds :pt_j :all {:order-by [:id] :offset 4}))
               ) "rows from id 5 on")
        (sql/update! ds :pt_j {:name "ADA"} {:id 1})
        (is (= "ADA" (:name (sql/get-by-id ds :pt_j 1))))
        (sql/delete! ds :pt_j {:id 1})
        (is (nil? (sql/get-by-id ds :pt_j 1)))))))

(deftest next-jdbc-transactions
  (doseq [s fx/servers]
    (testing (name s)
      (let [ds (reset-table! s)]
        (nj/with-transaction [tx ds]
          (sql/insert! tx :pt_j {:name "kept"}))
        (is (= ["kept"] (names ds)))
        (is (thrown? Exception
                     (nj/with-transaction [tx ds]
                       (sql/insert! tx :pt_j {:name "gone"})
                       (throw (ex-info "boom" {})))))
        (is (= ["kept"] (names ds)))
        (nj/with-transaction [tx ds]
          (sql/insert! tx :pt_j {:name "outer"})
          (try (nj/with-transaction [tx2 tx]
                 (sql/insert! tx2 :pt_j {:name "inner"})
                 (throw (ex-info "boom" {})))
               (catch Exception _ nil)))
        (is (= ["kept" "outer"] (names ds)))))))

(deftest read-only
  (doseq [s fx/servers]
    (testing (name s)
      (let [ds (reset-table! s)]
        (is (thrown? java.sql.SQLException
                     (nj/with-transaction [tx ds {:read-only true}]
                       (nj/execute! tx ["insert into pt_j (name) values ('x')"]))))
        (is (map? (nj/execute-one! ds ["insert into pt_j (name) values ('x')"])))
        (with-open [c (nj/get-connection (assoc ds :read-only true))]
          (is (= [{:one 1}] (nj/execute! c ["select 1 as one"])))
          (is (thrown? java.sql.SQLException
                       (nj/execute! c ["insert into pt_j (name) values ('y')"])))
          (is (= [{:one 1}] (nj/with-transaction [tx c] (nj/execute! tx ["select 1 as one"]))))
          (is (true? (.isReadOnly (jdbc.proto/connection (nj/conn-raw c))))))))))

(deftest read-only-transaction-restores-the-writable-connection
  (doseq [s fx/servers]
    (testing (name s)
      (let [ds (reset-table! s)]
        (with-open [c (nj/get-connection ds)]
          (is (= 4 (.getTransactionIsolation (jdbc.proto/connection (nj/conn-raw c)))))
          (is (thrown? java.sql.SQLException
                       (nj/with-transaction [tx c {:read-only true}]
                         (nj/execute! tx ["insert into pt_j (name) values ('x')"]))))
          (is (false? (.isReadOnly (jdbc.proto/connection (nj/conn-raw c)))) "flag off after SQL failure")
          (is (map? (nj/execute-one! c ["insert into pt_j (name) values ('after-sql')"])))
          (is (thrown? clojure.lang.ExceptionInfo
                       (nj/with-transaction [tx c {:read-only true}]
                         (throw (ex-info "boom" {})))))
          (is (false? (.isReadOnly (jdbc.proto/connection (nj/conn-raw c)))) "flag off after non-SQL throw")
          (is (map? (nj/execute-one! c ["insert into pt_j (name) values ('after-throw')"]))))))))

(deftest clojure-jdbc-read-only-atomic-restores
  (doseq [s fx/servers]
    (testing (name s)
      (reset-table! s)
      (with-open [c (jc/connection (str "jdbc:" (uri s)))]
        (is (thrown? java.sql.SQLException
                     (jc/atomic c {:read-only true}
                       (jc/execute! c ["insert into pt_j (name) values ('x')"]))))
        (is (false? (.isReadOnly (jdbc.proto/connection c))) "flag off after SQL failure")
        (is (some? (jc/execute! c ["insert into pt_j (name) values ('after-sql')"])))
        (is (thrown? clojure.lang.ExceptionInfo
                     (jc/atomic c {:read-only true}
                       (throw (ex-info "boom" {})))))
        (is (false? (.isReadOnly (jdbc.proto/connection c))) "flag off after non-SQL throw")
        (is (some? (jc/execute! c ["insert into pt_j (name) values ('after-throw')"])))))))

;; clojure.jdbc sends BEGIN, COMMIT and the savepoint statements after the
;; read-only flag is already on, so the allowlist has to pass every one of them.
(deftest nested-transactions-on-a-read-only-connection
  (doseq [s fx/servers]
    (testing (name s)
      (reset-table! s)
      (with-open [c (jc/connection (str "jdbc:" (uri s) "?read-only=true"))]
        (is (true? (.isReadOnly (jdbc.proto/connection c))))
        (is (= [{:one 1}]
               (jc/atomic c (jc/atomic c (jc/fetch c ["select 1 as one"]))))
            "commit, with a SAVEPOINT and RELEASE SAVEPOINT inside")
        (is (= [{:one 1}]
               (jc/atomic c
                          (try (jc/atomic c (throw (ex-info "inner" {})))
                               (catch clojure.lang.ExceptionInfo _ nil))
                          (jc/fetch c ["select 1 as one"])))
            "a failed inner block rolls back to its savepoint, and the outer one goes on")
        (is (thrown? clojure.lang.ExceptionInfo
                     (jc/atomic c {:read-only true} (throw (ex-info "outer" {}))))
            "an outer rollback")
        (is (= [{:one 1}] (jc/fetch c ["select 1 as one"])) "still usable afterwards")
        (is (thrown? java.sql.SQLException
                     (jc/execute! c ["insert into pt_j (name) values ('x')"])))))))
(deftest clojure-jdbc
  (doseq [s fx/servers]
    (testing (name s)
      (reset-table! s)
      (with-open [c (jc/connection (str "jdbc:" (uri s)))]
        (is (= [{:one 1}] (vec (jc/fetch c ["select 1 as one"]))))
        (let [r (vec (jc/insert! c :pt_j {:name "g"} {:returning true}))]
          (is (= [{:generated_key 1}] r)))
        (jc/atomic c (jc/execute! c ["insert into pt_j (name) values ('h')"]))
        (is (= 2 (count (jc/fetch c ["select * from pt_j"]))))
        (is (thrown? Exception
                     (jc/atomic c
                       (jc/execute! c ["insert into pt_j (name) values ('i')"])
                       (throw (ex-info "boom" {})))))
        (is (= 2 (count (jc/fetch c ["select * from pt_j"]))))))))

(deftest clojure-jdbc-fetch-reads-every-type
  ;; jdbc.core/fetch passes each value through ISQLResultSetReadColumn, which
  ;; clojure.jdbc extends to Object only. jolt dispatches that extension for
  ;; java.time values as of jolt-lang/jolt#1987
  (doseq [s fx/servers]
    (testing (name s)
      (with-open [c (jc/connection (str "jdbc:" (uri s)))]
        (let [row (first (jc/fetch c ["select cast('2026-12-01' as date) as d,
                                              cast('2026-12-01 13:00:00.123456' as datetime(6)) as dt,
                                              cast('13:00:00' as time) as t,
                                              cast(1 as signed) as n, 1.50 as amount, 'x' as str,
                                              cast(18446744073709551615 as unsigned) as big,
                                              null as nothing"]))]
          (is (= (java.time.LocalDate/of 2026 12 1) (:d row)))
          (is (= (java.time.LocalDateTime/of 2026 12 1 13 0 0 123456000) (:dt row)))
          (is (= (java.time.LocalTime/of 13 0) (:t row)))
          (is (= 1 (:n row)))
          (is (= 1.50M (:amount row)))
          (is (= "x" (:str row)))
          (is (= 18446744073709551615N (:big row)))
          (is (contains? row :nothing))
          (is (nil? (:nothing row))))
        (is (= [["d"] [(java.time.LocalDate/of 2026 12 1)]]
               (jc/fetch c ["select cast('2026-12-01' as date) as d"] {:as-rows? true :header? true})))))))

(deftest driver-manager
  (doseq [s fx/servers]
    (testing (name s)
      (with-open [c (java.sql.DriverManager/getConnection (str "jdbc:" (uri s)))]
        (is (instance? java.sql.Connection c))))))

(deftest update-count-is-rows-matched
  (doseq [s fx/servers]
    (testing (name s)
      (let [ds (reset-table! s)]
        (sql/insert! ds :pt_j {:name "same"})
        (sql/insert! ds :pt_j {:name "other"})
        (is (= 1 (:next.jdbc/update-count (nj/execute-one! ds ["update pt_j set name = 'same' where name = 'same'"])))
            "a matched row already holding the value is counted, as with Connector/J")
        (is (= 2 (:next.jdbc/update-count (nj/execute-one! ds ["update pt_j set name = 'same'"]))))
        (is (= 0 (:next.jdbc/update-count (nj/execute-one! ds ["update pt_j set name = 'x' where id = -1"]))))))))

(deftest class-names-registered
  (doseq [n ["com.mysql.cj.jdbc.Driver" "com.mysql.jdbc.Driver" "org.mariadb.jdbc.Driver"]]
    (is (some? (Class/forName n)))))

(deftest isolation-default
  (doseq [s fx/servers]
    (testing (name s)
      (is (= "REPEATABLE-READ"
             (:transaction_isolation
              (first (nj/execute! (fx/spec s) ["select @@transaction_isolation as transaction_isolation"]))))))))

;; InnoDB's information_schema.innodb_trx is a cache refreshed at most every
;; 100 ms, so the reads wait past that.
(defn- trx-level [c]
  (Thread/sleep 300)
  (:trx_isolation_level
   (first (nj/execute! c ["select trx_isolation_level from information_schema.innodb_trx where trx_mysql_thread_id = connection_id()"]))))

(defn- session-level [c]
  (:l (first (nj/execute! c ["select @@transaction_isolation as l"]))))

(deftest isolation-reaches-the-server
  (doseq [s fx/servers]
    (testing (name s)
      (let [ds (reset-table! s)]
        (with-open [c (nj/get-connection ds)]
          (let [raw (jdbc.proto/connection (nj/conn-raw c))]
            (testing "outside a transaction it sets the session level, and reads come from the server"
              (.setTransactionIsolation raw 2)
              (is (= "READ-COMMITTED" (session-level c)))
              (is (= 2 (.getTransactionIsolation raw)))
              (nj/execute! c ["set session transaction isolation level serializable"])
              (is (= 8 (.getTransactionIsolation raw)))
              (.setTransactionIsolation raw 4))
            (testing "with-transaction's level applies to that transaction, then the old one comes back"
              (nj/with-transaction [tx c {:isolation :serializable}]
                (nj/execute! tx ["select * from pt_j"])
                (is (= "SERIALIZABLE" (trx-level tx))))
              (is (= "REPEATABLE-READ" (session-level c)))
              (nj/with-transaction [tx c {:isolation :read-committed}]
                (sql/insert! tx :pt_j {:name "rc"})
                (is (= "READ COMMITTED" (trx-level tx))))
              (is (= ["rc"] (names c))))
            (testing "mid-transaction, after a statement, the work isn't committed and the level waits for the next transaction"
              (is (thrown? Exception
                           (nj/with-transaction [tx c]
                             (sql/insert! tx :pt_j {:name "gone"})
                             (.setTransactionIsolation (jdbc.proto/connection (nj/conn-raw tx)) 8)
                             (is (= "REPEATABLE READ" (trx-level tx)))
                             (throw (ex-info "boom" {})))))
              (is (= ["rc"] (names c)))
              (.setTransactionIsolation raw 4))
            (testing "levels outside JDBC's four are refused"
              (is (thrown? java.sql.SQLException (.setTransactionIsolation raw 0)))
              (is (thrown? java.sql.SQLException (.setTransactionIsolation raw 3))))))))))

(deftest isolation-on-a-read-only-connection
  (doseq [s fx/servers]
    (testing (name s)
      (reset-table! s)
      (with-open [c (nj/get-connection (fx/spec s :read-only true))]
        (nj/with-transaction [tx c {:isolation :read-committed}]
          (nj/execute! tx ["select * from pt_j"])
          (is (= "READ COMMITTED" (trx-level tx))))
        (is (= 1 (:r (first (nj/execute! c ["select @@transaction_read_only as r"]))))
            "the session stays read-only")))))

(deftest errors-carry-the-code-and-sqlstate
  (doseq [s fx/servers]
    (testing (name s)
      (let [ds (reset-table! s)
            codes (fn [f] (try (f) nil
                               (catch java.sql.SQLException e
                                 [(class e) (.getErrorCode e) (.getSQLState e)])))]
        (nj/execute! ds ["insert into pt_j (id, name) values (1, 'a')"])
        (is (= [java.sql.SQLException 1062 "23000"]
               (codes #(nj/execute! ds ["insert into pt_j (id, name) values (1, 'b')"])))
            "a duplicate key")
        (is (= [java.sql.SQLException 1146 "42S02"]
               (codes #(nj/execute! ds ["select * from pt_no_such_table"])))
            "a missing table")
        (is (= [java.sql.BatchUpdateException 1062 "23000"]
               (codes #(nj/execute-batch! ds "insert into pt_j (id, name) values (?, ?)" [[2 "c"] [1 "d"]] {})))
            "a batch")
        (is (= [java.sql.SQLException 1045 "28000"]
               (codes #(nj/execute! (str "mysql://root:wrong-pw@127.0.0.1:" (get-in (fx/config) [s :port]) "/phuttan")
                                    ["select 1"])))
            "a refused login")))))

(deftest error-hides-password
  (doseq [s fx/servers]
    (testing (name s)
      (let [pw (:password (fx/config))
            e (try (nj/execute! (uri s) ["selec 1"]) nil
                   (catch java.sql.SQLException e e))
            msg (when e (ex-message e))
            names-host? (boolean (and msg (str/includes? msg "127.0.0.1")))
            has-pw? (boolean (and msg (str/includes? msg pw)))]
        (is (some? e))
        (is names-host? "syntax error message names the host")
        (is (not has-pw?) "syntax error message hides the password")))))

(deftest connect-failure-hides-password
  (doseq [s fx/servers]
    (testing (name s)
      (let [bad (str "mysql://root:wr0ng-p%40ss-XYZ@127.0.0.1:" (get-in (fx/config) [s :port]) "/phuttan")
            e (try (nj/execute! bad ["select 1"]) nil
                   (catch java.sql.SQLException e e))
            msgs (map ex-message (take-while some? (iterate ex-cause e)))
            data (pr-str (ex-data e))
            texts (cons data msgs)
            msg (first msgs)
            any-has? (fn [needle] (boolean (some (fn [t] (and t (str/includes? t needle))) texts)))
            names-host? (boolean (and msg (str/includes? msg "127.0.0.1")))
            auth? (boolean (and msg (str/includes? msg "Access denied")))]
        (is (some? e) "bad password throws java.sql.SQLException")
        (is names-host? "connect failure names the host")
        (is auth? "message is the auth failure")
        (is (not (any-has? "wr0ng-p@ss-XYZ")) "decoded password absent")
        (is (not (any-has? "wr0ng-p%40ss-XYZ")) "encoded password absent")
        (is (not (any-has? "wr0ng")) "no password fragment")))))
