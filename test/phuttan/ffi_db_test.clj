(ns phuttan.ffi-db-test
  "Checks the MYSQL_FIELD offsets in phuttan.ffi against both servers."
  (:require [clojure.test :refer [deftest is testing]]
            [jolt.ffi :as ffi]
            [phuttan.db-fixture :as fx]
            [phuttan.ffi :as f]))

(defn- exec! [m sql]
  (let [bs (.getBytes sql "UTF-8")
        rc (f/with-c-strings [sql] (fn [p] (f/mysql_real_query m p (alength bs))))]
    (when-not (zero? rc)
      (throw (ex-info (str "query failed (errno " (f/mysql_errno m) "): " (f/mysql_error m)
                           ", sql: " sql) {})))))

(defn- connect [server]
  (f/ensure-loaded!)
  (let [m (f/mysql_init ffi/null)
        cfg (fx/spec server)
        r (f/with-c-strings [(:host cfg) (:user cfg) (:password cfg) (:dbname cfg)]
            (fn [h u pw db] (f/mysql_real_connect m h u pw db (:port cfg) ffi/null 0)))]
    (when (ffi/null? r)
      (let [msg (f/mysql_error m)]
        (f/mysql_close m)
        (throw (ex-info (str "connect to " (:host cfg) " failed: " msg) {}))))
    m))

(deftest field-offsets
  (doseq [server fx/servers]
    (testing (name server)
      (let [m (connect server)]
        (try
          (exec! m "DROP TABLE IF EXISTS f")
          (exec! m "CREATE TABLE f (i INT UNSIGNED, t TINYINT(1), v VARCHAR(10), b BLOB, d DECIMAL(10,2))")
          (exec! m "SELECT * FROM f")
          (let [res (f/mysql_store_result m)]
            (when (ffi/null? res)
              (throw (ex-info (str "store_result failed (errno " (f/mysql_errno m) "): " (f/mysql_error m)) {})))
            (try
              (let [fields (mapv (fn [i] (f/read-field res i)) (range (f/mysql_num_fields res)))]
                (is (= ["i" "t" "v" "b" "d"] (mapv :name fields)))
                (is (= [3 1 253 252 246] (mapv :type fields)))
                (is (pos? (bit-and 32 (:flags (nth fields 0)))) "UNSIGNED flag")
                (is (= 1 (:length (nth fields 1))) "TINYINT(1) length")
                (is (= 63 (:charsetnr (nth fields 3))) "BLOB is binary")
                (is (not= 63 (:charsetnr (nth fields 2))) "VARCHAR is not")
                (is (zero? (mod (:length (nth fields 2)) 10))))
              (finally (f/mysql_free_result res))))
          (exec! m "DROP TABLE IF EXISTS f")
          (finally (f/mysql_close m)))))))
