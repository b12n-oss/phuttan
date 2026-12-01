(ns phuttan.sql-test
  (:require [clojure.test :refer [deftest is are]]
            [clojure.string]
            [phuttan.sql :as sql]))

(defn kinds [s & [opts]]
  (mapv (juxt :kind #(sql/token-text s %)) (sql/scan s (or opts {}))))

(deftest scan-basics
  (is (= [[:word "select"] [:placeholder "?"] [:other ","] [:string "'a?b'"]]
         (kinds "select ?, 'a?b'")))
  (is (= [[:word "a"] [:ident "`x``y`"] [:string "\"q\"\"r\""]] (kinds "a `x``y` \"q\"\"r\""))))

(deftest scan-comments
  (is (= [[:word "a"] [:comment "-- c ?"] [:word "b"]] (kinds "a -- c ?\nb")))
  (is (= [[:word "a"] [:other "-"] [:other "-"] [:word "1"]] (kinds "a --1")) "--1 is not a comment")
  (is (= [[:word "a"] [:comment "# x"]] (kinds "a # x")))
  (is (= [[:comment "/* ? */"] [:word "a"]] (kinds "/* ? */ a")))
  (is (= [[:exec-comment "/*!50000 x */"]] (kinds "/*!50000 x */")))
  (is (= [[:exec-comment "/*M! x */"]] (kinds "/*M! x */"))))

(deftest scan-backslash-mode
  ;; default: \' escapes, so the string runs to the end
  (is (= [[:string "'a\\' , ?"]] (mapv (juxt :kind #(sql/token-text "'a\\' , ?" %)) (sql/scan "'a\\' , ?"))))
  (is (:unterminated (first (sql/scan "'a\\' , ?"))))
  ;; NO_BACKSLASH_ESCAPES: 'a\' is a whole string, and the ? after it counts
  (is (= [[:string "'a\\'"] [:other ","] [:placeholder "?"]]
         (kinds "'a\\' , ?" {:backslash-escapes? false}))))

(deftest scan-punctuation
  (is (= [:word :semicolon :lparen :rparen] (mapv :kind (sql/scan "a;()")))))

(deftest scan-is-linear
  (let [big (apply str "select ? /* " (repeat 500000 "x") " */")
        t0 (System/currentTimeMillis)]
    (is (= 3 (count (sql/scan big))))
    (is (< (- (System/currentTimeMillis) t0) 5000))))

(def esc (fn [s] (clojure.string/replace s "'" "\\'")))

(deftest literal-table
  (are [v sql] (= sql (phuttan.sql/literal v esc))
    nil "NULL"   true "1"   false "0"   42 "42"   -7 "-7"
    18446744073709551615N "18446744073709551615"
    1.5 "1.5"   1E+3M "1000"   0.000001M "0.000001"
    "it's" "'it\\'s'"   :kw "'kw'"
    (byte-array [0 -1 65]) "X'00FF41'"   (byte-array 0) "X''"
    (java.time.LocalDate/of 2026 12 1) "'2026-12-01'"
    (java.time.LocalDateTime/of 2026 12 1 13 0) "'2026-12-01 13:00:00'"
    (java.time.LocalDateTime/of 2026 12 1 13 0 5 123456000) "'2026-12-01 13:00:05.123456'"
    (java.time.LocalTime/of 9 5 7) "'09:05:07'"
    (java.time.Instant/parse "2026-12-01T02:00:00Z") "'2026-12-01 02:00:00'"))

(deftest literal-refusals
  (is (thrown? clojure.lang.ExceptionInfo (phuttan.sql/literal ##NaN esc)))
  (is (thrown? clojure.lang.ExceptionInfo (phuttan.sql/literal ##Inf esc)))
  (is (thrown? clojure.lang.ExceptionInfo (phuttan.sql/literal 1/3 esc)))
  (is (thrown? clojure.lang.ExceptionInfo (phuttan.sql/literal {:a 1} esc)))
  (let [e (try (phuttan.sql/literal {:secret "pw"} esc) (catch clojure.lang.ExceptionInfo e e))]
    (is (not (clojure.string/includes? (ex-message e) "pw")))
    (is (:jdbc/sql-error (ex-data e)))))

(deftest inline-placeholders
  (is (= "select 1, 'a?' -- ?\n, 'x'"
         (phuttan.sql/inline "select ?, 'a?' -- ?\n, ?" [1 "x"] {:escape esc})))
  (is (= "select 'a\\', 2" (phuttan.sql/inline "select 'a\\', ?" [2] {:escape esc :backslash-escapes? false})))
  (is (= "select 1" (phuttan.sql/inline "select 1" [] {:escape esc}))))

(deftest inline-count-mismatch
  (let [e (try (phuttan.sql/inline "select ?, ?" [1] {:escape esc}) (catch clojure.lang.ExceptionInfo e e))]
    (is (= {:expected 2 :got 1} (select-keys (ex-data e) [:expected :got])))
    (is (not (clojure.string/includes? (ex-message e) "select")))))

(deftest scan-unterminated-markers
  (is (= [true] (mapv :unterminated (sql/scan "`x"))))
  (is (= [true] (mapv :unterminated (sql/scan "/* x"))))
  (is (= [true] (mapv :unterminated (sql/scan "/*! x"))))
  (is (= [true] (mapv :unterminated (sql/scan "/*/"))))
  (is (= [nil nil nil] (mapv :unterminated (sql/scan "`x` /* c */ /*! d */")))))
