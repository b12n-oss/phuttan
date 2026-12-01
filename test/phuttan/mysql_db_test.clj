(ns phuttan.mysql-db-test
  "phuttan.mysql against both throwaway servers."
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [phuttan.db-fixture :as fx]
            [phuttan.mysql :as m]))

(defn- with-conn
  "Runs (f h) on a fresh connection to server, dropping the pt_ tables named
  in tables before and after."
  [server tables f]
  (let [h (m/connect (fx/spec server))
        drop-all (fn [] (doseq [t tables] (m/execute-any h (str "DROP TABLE IF EXISTS " t) [])))]
    (try (drop-all)
         (f h)
         (finally (try (drop-all) (finally (m/close h)))))))

(defn- row-map [{:keys [labels rows]}]
  (zipmap (map keyword labels) (first rows)))

(deftest handle-prints-without-password
  (doseq [s fx/servers]
    (let [h (m/connect (fx/spec s))
          pw (:password (fx/config))]
      (try (is (not (str/includes? (str h) pw)))
           (is (not (str/includes? (pr-str h) pw)))
           ;; jolt's str and pr-str don't call a registered toString for a
           ;; tagged table (they print #object[:object 0x..]); .toString does.
           (is (str/includes? (.toString h) "127.0.0.1"))
           (is (not (str/includes? (.toString h) pw)))
           (finally (m/close h) (m/close h))))))

(deftest failed-login-names-host-not-password
  (doseq [s fx/servers]
    (let [e (try (m/connect (fx/spec s :password "p@ss:w/rd%#")) nil
                 (catch clojure.lang.ExceptionInfo e e))]
      (is (some? e))
      (is (= 1045 (:errno (ex-data e))))
      (is (str/includes? (ex-message e) "127.0.0.1"))
      (is (not (str/includes? (str (ex-message e) (pr-str (ex-data e))) "p@ss"))))))

(def ^:private dec-val (bigdec "12345678901234567890123456789012345.123456789012345678901234567890"))
(def ^:private str-val "x\u0000y'\\\"😀")

(deftest round-trip-types
  (doseq [s fx/servers]
    (testing (name s)
      (with-conn s ["pt_types"]
        (fn [h]
          (m/execute-any h "CREATE TABLE pt_types (id INT AUTO_INCREMENT PRIMARY KEY, n BIGINT UNSIGNED, `dec` DECIMAL(65,30), s VARCHAR(50), b BLOB, d DATE, dt DATETIME(6), tm TIME, flag TINYINT(1), bits BIT(3), j JSON, e ENUM('a','b'))" [])
          (m/execute-any h "INSERT INTO pt_types (n, `dec`, s, b, d, dt, tm, flag, bits, j, e) VALUES (?,?,?,?,?,?,?,?,?,?,?)"
                         [18446744073709551615N dec-val str-val (byte-array [0 -1 0 65])
                          (java.time.LocalDate/of 2026 12 1)
                          (java.time.LocalDateTime/of 2026 12 1 13 0 0 123456000)
                          "-838:59:59" true (byte-array [5]) "{\"a\": 1}" "b"])
          (let [row (row-map (m/execute-any h "SELECT * FROM pt_types" []))]
            (is (= 18446744073709551615N (:n row)))
            (is (= dec-val (:dec row)))
            (is (= str-val (:s row)))
            (is (= [0 -1 0 65] (vec (:b row))))
            (is (= (java.time.LocalDate/of 2026 12 1) (:d row)))
            (is (= (java.time.LocalDateTime/of 2026 12 1 13 0 0 123456000) (:dt row)))
            (is (= "-838:59:59" (:tm row)))
            (is (= true (:flag row)))
            (is (= [5] (vec (:bits row))))
            (is (= "b" (:e row)))
            (is (string? (:j row)))
            (is (str/includes? (:j row) "\"a\""))))))))

(deftest nulls-and-empty-strings
  (doseq [s fx/servers]
    (testing (name s)
      (with-conn s ["pt_nulls"]
        (fn [h]
          (m/execute-any h "CREATE TABLE pt_nulls (id INT, n BIGINT, s VARCHAR(10), b BLOB, d DATE, dt DATETIME, f DOUBLE, `dec` DECIMAL(5,2))" [])
          (m/execute-any h "INSERT INTO pt_nulls VALUES (?,?,?,?,?,?,?,?)" (vec (repeat 8 nil)))
          (let [r (m/execute-any h "SELECT * FROM pt_nulls" [])]
            (is (= [(vec (repeat 8 nil))] (:rows r))))
          (m/execute-any h "DELETE FROM pt_nulls" [])
          (m/execute-any h "INSERT INTO pt_nulls (s) VALUES (?)" [""])
          (is (= "" (:s (row-map (m/execute-any h "SELECT * FROM pt_nulls" []))))))))))

(deftest zero-date-stays-string
  (doseq [s fx/servers]
    (testing (name s)
      (with-conn s ["pt_zd"]
        (fn [h]
          (m/execute-any h "CREATE TABLE pt_zd (d DATE)" [])
          (m/execute-any h "SET SESSION sql_mode=''" [])
          (m/execute-any h "INSERT INTO pt_zd VALUES ('0000-00-00')" [])
          (is (= [["0000-00-00"]] (:rows (m/execute-any h "SELECT d FROM pt_zd" [])))))))))

(deftest insert-ids-and-counts
  (doseq [s fx/servers]
    (testing (name s)
      (with-conn s ["pt_ids"]
        (fn [h]
          (m/execute-any h "CREATE TABLE pt_ids (id INT AUTO_INCREMENT PRIMARY KEY, v INT)" [])
          (is (= 1 (:insert-id (m/execute-any h "INSERT INTO pt_ids (v) VALUES (?)" [1]))))
          (is (= 2 (:insert-id (m/execute-any h "INSERT INTO pt_ids (v) VALUES (?)" [2]))))
          (let [r (m/execute-any h "INSERT INTO pt_ids (v) VALUES (?), (?)" [3 4])]
            (is (= 2 (:count r)))
            (is (= 3 (:insert-id r))
                "multi-row INSERT reports the first id")
            (is (= [] (:labels r))))
          (let [r (m/execute-any h "SELECT v FROM pt_ids ORDER BY id" [])]
            (is (= ["v"] (:labels r)))
            (is (= [[1] [2] [3] [4]] (:rows r)))
            (is (= 0 (:count r)))
            (is (= 0 (:insert-id r))))
          (is (= 4 (m/update! h "UPDATE pt_ids SET v = v + 1" [])))
          (is (= {:labels ["v"] :rows [[2] [3] [4] [5]]}
                 (m/query-raw h "SELECT v FROM pt_ids ORDER BY id" []))))))))

(deftest errors
  (doseq [s fx/servers]
    (testing (name s)
      (let [h (m/connect (fx/spec s))]
        (try
          (let [e (try (m/execute-any h "SELEC 1" []) nil
                       (catch clojure.lang.ExceptionInfo e e))]
            (is (some? e))
            (is (= 1064 (:errno (ex-data e))))
            (is (= "42000" (:sqlstate (ex-data e))))
            (is (true? (:jdbc/sql-error (ex-data e))))
            (is (str/starts-with? (ex-message e) "MySQL error 1064 (42000) on 127.0.0.1:")))
          (is (thrown? clojure.lang.ExceptionInfo (m/execute-any h "select ?" [])))
          (is (= [[1]] (:rows (m/execute-any h "select 1" []))) "connection still works")
          (finally (m/close h)))))))

(deftest closed-handle-throws
  (let [h (m/connect (fx/spec :mysql))]
    (m/close h)
    (is (thrown? clojure.lang.ExceptionInfo (m/execute-any h "select 1" [])))))

(deftest max-params-constant
  (is (= 65535 (m/max-params nil))))

(deftest backslash-mode
  (doseq [s fx/servers]
    (testing (name s)
      (with-conn s ["pt_bs"]
        (fn [h]
          (m/execute-any h "CREATE TABLE pt_bs (s VARCHAR(20))" [])
          (m/execute-any h "SET SESSION sql_mode='NO_BACKSLASH_ESCAPES'" [])
          (m/execute-any h "INSERT INTO pt_bs VALUES (?)" ["a\\b'c"])
          (is (= [["a\\b'c"]] (:rows (m/execute-any h "SELECT s FROM pt_bs" []))))
          (is (= [["a\\" 7]] (:rows (m/execute-any h "select 'a\\', ?" [7]))))
          (m/execute-any h "SET SESSION sql_mode=''" [])
          (m/execute-any h "DELETE FROM pt_bs" [])
          (m/execute-any h "INSERT INTO pt_bs VALUES (?)" ["a\\b'c"])
          (is (= [["a\\b'c"]] (:rows (m/execute-any h "SELECT s FROM pt_bs" [])))))))))

(deftest backslash-mode-from-comment-led-set
  (doseq [s fx/servers]
    (testing (name s)
      (let [h (m/connect (fx/spec s))]
        (try
          (m/execute-any h "/* x */ SET SESSION sql_mode='NO_BACKSLASH_ESCAPES'" [])
          (is (= [["a\\" 7]] (:rows (m/execute-any h "select 'a\\', ?" [7]))))
          (finally (m/close h)))))))

(deftest unsigned-64-bit-ids
  (doseq [s fx/servers]
    (testing (name s)
      (with-conn s ["pt_big"]
        (fn [h]
          (m/execute-any h "CREATE TABLE pt_big (id BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY, a INT) AUTO_INCREMENT=9223372036854775808" [])
          (let [r (m/execute-any h "INSERT INTO pt_big (a) VALUES (?)" [1])]
            (is (= 9223372036854775808N (:insert-id r)))
            (is (pos? (:insert-id r)))
            (is (= 1 (:count r))))
          (m/execute-any h "DROP TABLE pt_big" [])
          (m/execute-any h "CREATE TABLE pt_big (id BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY) AUTO_INCREMENT=18446744073709551610" [])
          (is (= 18446744073709551610N
                 (:insert-id (m/execute-any h "INSERT INTO pt_big VALUES (NULL)" [])))))))))

(deftest batch
  (doseq [s fx/servers]
    (testing (name s)
      (with-conn s ["pt_b"]
        (fn [h]
          (m/execute-any h "CREATE TABLE pt_b (id INT AUTO_INCREMENT PRIMARY KEY, a INT, UNIQUE KEY (a))" [])
          (let [rs (m/execute-batch h "insert into pt_b (a) values (?)" [[1] [2] [3]])]
            (is (= [1 1 1] (mapv :count rs)))
            (is (every? pos? (mapv :insert-id rs))))
          (is (thrown? clojure.lang.ExceptionInfo
                       (m/execute-batch h "insert into pt_b (a) values (?)" [[10] [11] [10]])))
          (is (= [[0]] (:rows (m/execute-any h "select count(*) from pt_b where a in (10, 11)" []))))
          ;; inside an open transaction the batch doesn't commit or roll back on its own
          (m/execute-any h "BEGIN" [])
          (m/execute-batch h "insert into pt_b (a) values (?)" [[20] [21]])
          (m/execute-any h "ROLLBACK" [])
          (is (= [[0]] (:rows (m/execute-any h "select count(*) from pt_b where a in (20, 21)" [])))))))))

(deftest blocking-call-leaves-other-threads-running
  (let [h (m/connect (fx/spec :mysql))]
    (try
      (let [stop (atom false) rounds (atom 0)
            other (future (while (not @stop)
                            (count (mapv str (range 20000)))
                            (Thread/sleep 10)
                            (swap! rounds inc)))
            r (m/execute-any h "select sleep(2)" [])]
        (reset! stop true)
        @other
        (is (= [[0]] (:rows r)))
        (is (> @rounds 20) (str "only " @rounds " rounds")))
      (finally (m/close h)))))

(deftest call-with-result-sets-leaves-the-handle-usable
  (doseq [s fx/servers]
    (testing (name s)
      (let [h (m/connect (fx/spec s))]
        (try
          (m/execute-any h "DROP PROCEDURE IF EXISTS pt_p" [])
          (m/execute-any h "CREATE PROCEDURE pt_p() BEGIN SELECT 1 AS a; SELECT 2 AS b; END" [])
          (let [r (m/execute-any h "CALL pt_p()" [])]
            (is (= ["a"] (:labels r)))
            (is (= [[1]] (:rows r))))
          (is (= [[3]] (:rows (m/execute-any h "select 3" []))))
          (finally
            (try (m/execute-any h "DROP PROCEDURE IF EXISTS pt_p" [])
                 (finally (m/close h)))))))))
