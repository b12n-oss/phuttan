(ns phuttan.read-only-test
  (:require [clojure.test :refer [deftest is]]
            [clojure.string]
            [phuttan.read-only]))

(def allowed
  ["SELECT 1" "  select * from t where a = 'delete'" "/* c */ SELECT 1" "-- c\nSELECT 1" "SELECT 1;" "SELECT 1 ; -- trailing"
   "(SELECT 1) UNION (SELECT 2)" "SELECT a FROM t FOR UPDATE" "SELECT 1 INTO @x"
   "WITH c AS (SELECT 1) SELECT * FROM c" "WITH RECURSIVE c (n) AS (SELECT 1 UNION ALL SELECT n+1 FROM c WHERE n < 3) SELECT * FROM c"
   "SHOW TABLES" "DESCRIBE t" "DESC t" "EXPLAIN t" "EXPLAIN SELECT 1" "EXPLAIN FORMAT=TREE SELECT 1" "EXPLAIN ANALYZE SELECT 1"
   "EXPLAIN FOR CONNECTION 7" "DESCRIBE t col" "DESC t"
   "DESCRIBE db.t" "DESC `db`.`t`" "DESCRIBE db.t col" "EXPLAIN db.t" "DESCRIBE db.t 'c%'"
   "BEGIN" "BEGIN WORK" "START TRANSACTION" "START TRANSACTION READ ONLY" "START TRANSACTION WITH CONSISTENT SNAPSHOT, READ ONLY"
   "COMMIT" "COMMIT WORK AND NO CHAIN" "ROLLBACK" "ROLLBACK TO SAVEPOINT jdbc_sp_0" "ROLLBACK WORK TO s1"
   "SAVEPOINT jdbc_sp_0" "RELEASE SAVEPOINT jdbc_sp_0" "SELECT `delete` FROM t"])

;; A known gap in the client check: under ANSI_QUOTES the "..." string is an
;; identifier, so the \ is not an escape and the INTO OUTFILE behind it is real,
;; but the check reads "\" INTO OUTFILE '/tmp/x' -- " as one string. It is guarded
;; at connect instead: a read-only connect refuses a session whose sql_mode has
;; ANSI_QUOTES (see read_only_db_test). Pinned here so a change to the scanner
;; shows up as a decision rather than a surprise.
(deftest ansi-quotes-statement-passes-the-client-check-by-design
  (is (phuttan.read-only/allowed? "SELECT 1 AS \"\\\" INTO OUTFILE '/tmp/x' -- \"" true)))

(def refused
  {"SET SESSION TRANSACTION READ WRITE" "SET"  "set autocommit=1" "SET"
   "INSERT INTO t VALUES (1)" "INSERT"  "update t set a=1" "UPDATE"  "DELETE FROM t" "DELETE"
   "REPLACE INTO t VALUES (1)" "REPLACE"  "CREATE TEMPORARY TABLE x (a int)" "CREATE"  "DROP TABLE t" "DROP"
   "TRUNCATE t" "TRUNCATE"  "LOCK TABLES t READ" "LOCK"  "CALL p()" "CALL"  "DO SLEEP(1)" "DO"  "HANDLER t OPEN" "HANDLER"
   "LOAD DATA INFILE 'x' INTO TABLE t" "LOAD"  "USE other" "USE"  "XA START 'x'" "XA"
   "START TRANSACTION READ WRITE" "START"  "BEGIN NOT ATOMIC INSERT INTO t VALUES (1); END" "MULTIPLE"
   "BEGIN NOT ATOMIC SELECT 1 END" "BEGIN"
   "SELECT * FROM t INTO OUTFILE '/tmp/x'" "SELECT"  "SELECT * INTO DUMPFILE '/tmp/x' FROM t" "SELECT"
   "SELECT 1; DELETE FROM t" "MULTIPLE"  "SELECT 1; SELECT 2" "MULTIPLE"
   "WITH c AS (SELECT 1) DELETE FROM t" "WITH"  "WITH c AS (SELECT 1) UPDATE t SET a=1" "WITH"
   "EXPLAIN ANALYZE FORMAT=JSON INTO @v DELETE t FROM t JOIN u ON 1" "DELETE"
   "EXPLAIN INTO @v UPDATE t SET a=1" "UPDATE"
   "EXPLAIN ANALYZE FORMAT=JSON INTO @'v' DELETE t FROM t JOIN u ON 1" "DELETE"
   "EXPLAIN FORMAT=JSON INTO @\"v\" UPDATE t SET a=1" "UPDATE"
   "EXPLAIN FOR SCHEMA s DELETE FROM t" "DELETE"
   "EXPLAIN FOR SCHEMA s" "EXPLAIN"
   "EXPLAIN FOR CONNECTION 7 DELETE FROM t" "EXPLAIN"
   "EXPLAIN FOR CONNECTION x" "EXPLAIN"
   "EXPLAIN t c extra" "EXPLAIN"
   "DESCRIBE db.t c extra" "EXPLAIN"  "DESCRIBE db..t" "EXPLAIN"  "DESCRIBE db. t . u" "EXPLAIN"
   "EXPLAIN db.t DELETE FROM t" "EXPLAIN"
   "EXPLAIN ANALYZE DELETE t FROM t JOIN u" "DELETE"  "EXPLAIN FORMAT=TREE UPDATE t SET a=1" "UPDATE"
   "/*!50000 DELETE FROM t */" "/*!"  "SELECT 1 /*! , (SELECT 1) INTO OUTFILE '/tmp/x' */" "/*!"  "/*M! DELETE FROM t */" "/*!"
   "" "EMPTY"  "  -- only a comment" "EMPTY"  "TABLE t" "TABLE"})

(deftest allowed-statements
  (doseq [s allowed] (is (phuttan.read-only/allowed? s true) s)))

(deftest refused-statements
  (doseq [[s kw] refused]
    (let [e (try (phuttan.read-only/check! s true) nil (catch clojure.lang.ExceptionInfo e e))]
      (is (= kw (:phuttan/refused (ex-data e))) s)
      (when e (is (:jdbc/sql-error (ex-data e)))))))

(deftest refusal-message-carries-no-sql
  (let [e (try (phuttan.read-only/check! "DELETE FROM secret_table" true) (catch clojure.lang.ExceptionInfo e e))]
    (is (not (clojure.string/includes? (ex-message e) "secret_table")))))

(deftest keyword-in-string-literal-does-not-count
  (is (phuttan.read-only/allowed? "SELECT 'x; DELETE FROM t'" true))
  ;; under NO_BACKSLASH_ESCAPES 'a\' ends, so the ; after it is real
  (is (not (phuttan.read-only/allowed? "SELECT 'a\\'; DELETE FROM t" false))))

(defn- refused-kw [s]
  (let [e (try (phuttan.read-only/check! s true) nil (catch clojure.lang.ExceptionInfo e e))]
    (when e [(:phuttan/refused (ex-data e)) (ex-message e)])))

(deftest non-keyword-first-token-names-no-sql
  (let [[kw msg] (refused-kw "'DELETE FROM secret_table'")]
    (is (= "NON-KEYWORD" kw))
    (is (not (clojure.string/includes? msg "secret_table"))))
  (is (= "NON-KEYWORD" (first (refused-kw " SELECT 1"))))
  (is (= "NON-KEYWORD" (first (refused-kw "(DELETE FROM t)")))))

(deftest into-must-be-followed-by-a-variable-or-plain-word
  (doseq [s ["SELECT 1 INTO OUTFILE '/x'" "SELECT 1 INTO\u0085OUTFILE '/x'"
             "SELECT 1 INTO" "SELECT 1 INTO 'x'"
             "WITH c AS (SELECT 1) SELECT 1 INTO OUTFILE '/x'"]]
    (is (some? (refused-kw s)) s))
  (is (phuttan.read-only/allowed? "SELECT 1 INTO @x" true)))

(deftest with-is-an-allowlist
  (doseq [s ["WITH c AS (SELECT 1) SET @a=1" "WITH c AS (SELECT 1) CALL p()" "WITH c AS (SELECT 1) DROP TABLE t"
             "WITH c AS (SELECT 1) CREATE TABLE t SELECT 1" "WITH c AS (SELECT 1) (DELETE FROM t)"
             "WITH c AS (SELECT 1)" "WITH" "WITH c AS SELECT 1 SELECT 1"]]
    (is (= "WITH" (first (refused-kw s))) s))
  (doseq [s ["WITH c AS (SELECT 1) SELECT * FROM c"
             "WITH RECURSIVE c (n) AS (SELECT 1 UNION ALL SELECT n+1 FROM c WHERE n < 3) SELECT * FROM c"
             "WITH a AS (SELECT 1), `b` (x, y) AS (SELECT 1, 2) (SELECT * FROM a)"]]
    (is (phuttan.read-only/allowed? s true) s)))

(deftest unterminated-tokens-are-refused
  (doseq [s ["SELECT 'x; DELETE FROM t" "SELECT `x; DELETE FROM t" "SELECT 1 /* ; DELETE FROM t"]]
    (is (= "UNTERMINATED" (first (refused-kw s))) s))
  (is (phuttan.read-only/allowed? "SELECT 1 /* ok */" true)))
