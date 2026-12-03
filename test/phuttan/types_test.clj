(ns phuttan.types-test
  (:require [clojure.test :refer [deftest is]]
            [phuttan.types]))

(defn d [t s & {:keys [length flags cs] :or {length 11 flags 0 cs 63}}]
  (phuttan.types/decode {:type t :length length :flags flags :charsetnr cs}
                        (when s (.getBytes s "UTF-8"))))

(deftest numbers
  (is (= 42 (d 3 "42")))
  (is (= -1 (d 8 "-1")))
  (is (= 2026 (d 13 "2026")))
  (is (= 18446744073709551615N (d 8 "18446744073709551615" :flags 32)))
  (is (= 1.5 (d 5 "1.5")))
  (is (= (bigdec "123456789012345678901234567890123.456789012345678901234567890000")
         (d 246 "123456789012345678901234567890123.456789012345678901234567890000"))))

(deftest tinyint-one-is-boolean
  (is (= true (d 1 "1" :length 1)))
  (is (= false (d 1 "0" :length 1)))
  (is (= true (d 1 "5" :length 1)))
  (is (= 7 (d 1 "7" :length 4))))

(deftest dates-and-times
  (is (= (java.time.LocalDate/of 2026 12 1) (d 10 "2026-12-01")))
  (is (= "0000-00-00" (d 10 "0000-00-00")))
  (is (= "2026-00-01" (d 10 "2026-00-01")))
  (is (= (java.time.LocalDateTime/parse "2026-12-01T13:00:00.123456") (d 7 "2026-12-01 13:00:00.123456")))
  (is (= (java.time.LocalDateTime/parse "2026-12-01T13:00:00") (d 12 "2026-12-01 13:00:00")))
  ;; DATETIME(3): the server sends exactly three digits, zeros kept
  (is (= (java.time.LocalDateTime/parse "2026-12-01T13:00:00.123") (d 12 "2026-12-01 13:00:00.123")))
  (is (= (java.time.LocalDateTime/of 2026 12 1 13 0 0 120000000) (d 12 "2026-12-01 13:00:00.120")))
  (is (= "0000-00-00 00:00:00" (d 12 "0000-00-00 00:00:00")))
  (is (= (java.time.LocalTime/parse "13:00:01") (d 11 "13:00:01")))
  (is (= "-838:59:59" (d 11 "-838:59:59")))
  (is (= "25:00:00" (d 11 "25:00:00"))))

(deftest strings-and-bytes
  (is (= "héllo 😀" (d 253 "héllo 😀" :cs 224)))
  (is (= "x\u0000y" (d 252 "x\u0000y" :cs 224)) "embedded NUL survives")
  (is (= [0 -1 0 65]
         (vec (phuttan.types/decode {:type 252 :length 4 :flags 128 :charsetnr 63}
                                    (byte-array [0 -1 0 65])))))
  (is (= "{\"a\": 1}" (d 245 "{\"a\": 1}")) "MySQL JSON is a string though charsetnr is 63")
  (is (= "b" (d 247 "b" :cs 224)))
  (is (= [5] (vec (phuttan.types/decode {:type 16 :length 3 :flags 32 :charsetnr 63} (byte-array [5])))))
  (is (nil? (d 3 nil)))
  (is (nil? (d 6 nil))))

(deftest impossible-nonzero-dates-stay-strings
  (is (= "2026-02-30" (d 10 "2026-02-30")) "ALLOW_INVALID_DATES: a DATE that doesn't exist")
  (is (= "2026-04-31 10:00:00" (d 12 "2026-04-31 10:00:00")) "DATETIME that doesn't exist")
  (is (= "2026-04-31 10:00:00" (d 7 "2026-04-31 10:00:00")) "TIMESTAMP that doesn't exist"))

(deftest varchar-follows-the-charset-rule
  (is (= "b" (d 15 "b" :cs 224)))
  (is (= [98] (vec (d 15 "b" :cs 63)))))
