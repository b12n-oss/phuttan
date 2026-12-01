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

(deftest driver-manager
  (doseq [s fx/servers]
    (testing (name s)
      (with-open [c (java.sql.DriverManager/getConnection (str "jdbc:" (uri s)))]
        (is (instance? java.sql.Connection c))))))

(deftest class-names-registered
  (doseq [n ["com.mysql.cj.jdbc.Driver" "com.mysql.jdbc.Driver" "org.mariadb.jdbc.Driver"]]
    (is (some? (Class/forName n)))))

(deftest isolation-default
  (doseq [s fx/servers]
    (testing (name s)
      (is (= "REPEATABLE-READ"
             (:transaction_isolation
              (first (nj/execute! (fx/spec s) ["select @@transaction_isolation as transaction_isolation"]))))))))

(deftest error-hides-password
  (doseq [s fx/servers]
    (testing (name s)
      (let [e (try (nj/execute! (uri s) ["selec 1"]) nil
                   (catch java.sql.SQLException e e))]
        (is (some? e))
        (is (str/includes? (ex-message e) "127.0.0.1"))
        (is (not (str/includes? (ex-message e) (:password (fx/config)))))))))
