(ns users-store.db-test
  "The users store against phuttan's throwaway MySQL 8 and MariaDB 11. Run
  from phuttan's root with jolt example:users-store, which starts and removes
  the containers and sets PHUTTAN_TEST_DB."
  (:require [clojure.edn :as edn]
            [clojure.test :as t :refer [deftest is testing]]
            [next.jdbc :as jdbc]
            [users-store.db :as db]))

(def servers [:mysql :mariadb])

(defn- config []
  (let [path (System/getenv "PHUTTAN_TEST_DB")]
    (when (or (nil? path) (= "" path))
      (throw (ex-info "PHUTTAN_TEST_DB is unset; run jolt example:users-store from phuttan's root" {})))
    (edn/read-string (slurp path))))

;; The JVM config map, :maximum-pool-size included.
(defn- datasource [server]
  (let [cfg (config)]
    (db/create-datasource {:dbtype "mysql" :dbname "phuttan" :host "127.0.0.1"
                           :port (get-in cfg [server :port])
                           :user "root" :password (:password cfg)
                           :maximum-pool-size 10})))

;; The users table as the JVM project's setup task creates it.
(def ^:private users-ddl
  "CREATE TABLE IF NOT EXISTS users (
     id INT AUTO_INCREMENT PRIMARY KEY,
     email VARCHAR(255) NOT NULL UNIQUE,
     name VARCHAR(255) NOT NULL,
     password_hash VARCHAR(255) NOT NULL,
     role ENUM('user', 'admin') DEFAULT 'user',
     created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
     updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
     INDEX idx_email (email),
     INDEX idx_created_at (created_at)
   ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4")

(defn- fresh [server]
  (let [ds (datasource server)]
    (jdbc/execute! ds [users-ddl])
    (jdbc/execute! ds ["TRUNCATE TABLE users"])
    ds))

(def ^:private ann {:email "ann@example.com" :name "Ann" :password-hash "h1"})

(deftest create-and-find
  (doseq [s servers]
    (testing (name s)
      (let [ds (fresh s)
            created (db/create-user! ds ann)]
        (is (= #{:id :email :created_at} (set (keys created))))
        (is (pos-int? (:id created)))
        (is (= "ann@example.com" (:email created)))
        (is (instance? java.time.LocalDateTime (:created_at created)))
        (let [by-id (db/find-user-by-id ds (:id created))]
          (is (= "Ann" (:name by-id)))
          (is (= "user" (:role by-id)) "the column default")
          (is (= by-id (db/find-user-by-email ds "ann@example.com"))))
        (is (nil? (db/find-user-by-id ds 999999)))
        (is (nil? (db/find-user-by-email ds "nobody@example.com")))))))

(deftest a-duplicate-email-is-refused
  (doseq [s servers]
    (testing (name s)
      (let [ds (fresh s)]
        (db/create-user! ds ann)
        (is (thrown? java.sql.SQLException (db/create-user! ds (assoc ann :name "Ann 2"))))
        (is (= 1 (count (db/list-users ds))))))))

(deftest update-and-delete
  (doseq [s servers]
    (testing (name s)
      (let [ds (fresh s)
            {:keys [id]} (db/create-user! ds ann)]
        (is (= "Annie" (:name (db/update-user! ds id {:name "Annie"}))))
        (is (= "Annie" (:name (db/update-user! ds id {:name "Annie"})))
            "an update that changes nothing still answers the row")
        (is (= "admin" (:role (db/update-user! ds id {:role "admin"}))))
        (let [moved (db/update-user! ds id {:id (+ id 100)})]
          (is (= (+ id 100) (:id moved)) "an :id change reads back by the new id")
          (db/update-user! ds (+ id 100) {:id id}))
        (is (nil? (db/update-user! ds 999999 {:name "x"})))
        (is (= 1 (:next.jdbc/update-count (db/delete-user! ds id))))
        (is (nil? (db/find-user-by-id ds id)))
        (is (= 0 (:next.jdbc/update-count (db/delete-user! ds id))))))))

(deftest list-newest-first-with-paging
  (doseq [s servers]
    (testing (name s)
      (let [ds (fresh s)]
        (doseq [[i day] [[1 "2026-01-01"] [2 "2026-01-03"] [3 "2026-01-02"]]]
          (db/create-user! ds {:email (str "u" i "@example.com") :name (str "U" i)
                               :password-hash "h" :created-at (str day " 10:00:00")}))
        (is (= ["U2" "U3" "U1"] (mapv :name (db/list-users ds))))
        (is (= ["U3"] (mapv :name (db/list-users ds :limit 1 :offset 1))))
        (is (= [] (db/list-users ds :limit 5 :offset 10)))))))

(defn -main [& _]
  (let [{:keys [fail error]} (t/run-tests 'users-store.db-test)]
    (System/exit (if (zero? (+ fail error)) 0 1))))
