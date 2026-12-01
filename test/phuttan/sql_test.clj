(ns phuttan.sql-test
  (:require [clojure.test :refer [deftest is]]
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
