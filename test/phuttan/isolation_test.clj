(ns phuttan.isolation-test
  "set-isolation! and get-isolation without a server: run-internal! is
  replaced, so these pin the statement order and the error handling."
  (:require [clojure.test :refer [deftest is testing]]
            [phuttan.mysql :as m]))

(defn- handle [fresh?]
  (let [h (jolt.host/tagged-table :phuttan/handle)]
    (jolt.host/ref-put! h :fresh-begin fresh?)
    (jolt.host/ref-put! h :host "db.example.invalid")
    h))

(defn- recording
  "A run-internal! stand-in that records each statement and throws for the
  ones in fail."
  [log fail]
  (fn [_h sql]
    (swap! log conj sql)
    (when (contains? fail sql)
      (throw (ex-info (str "failed: " sql) {:jdbc/sql-error true})))
    {:labels [] :rows [] :count 0 :insert-id 0}))

(def set-rc "SET SESSION TRANSACTION ISOLATION LEVEL READ COMMITTED")

(deftest set-isolation-statements
  (testing "a fresh transaction is restarted at the new level"
    (let [log (atom [])]
      (with-redefs [m/run-internal! (recording log #{})]
        (m/set-isolation! (handle true) 2 true))
      (is (= ["COMMIT" set-rc "BEGIN"] @log))))
  (testing "after a statement, or outside a transaction, only the session level is set"
    (doseq [[fresh? in-tx?] [[false true] [true false] [false false]]]
      (let [log (atom [])]
        (with-redefs [m/run-internal! (recording log #{})]
          (m/set-isolation! (handle fresh?) 2 in-tx?))
        (is (= [set-rc] @log)))))
  (testing "levels outside 1, 2, 4 and 8 send nothing"
    (doseq [level [0 3 16]]
      (let [log (atom [])]
        (with-redefs [m/run-internal! (recording log #{})]
          (is (thrown-with-msg? clojure.lang.ExceptionInfo #"Unsupported transaction isolation level"
                                (m/set-isolation! (handle true) level true))))
        (is (= [] @log))))))

(deftest set-isolation-failures
  (testing "a failed SET still begins again, and SET's error is thrown"
    (let [log (atom [])]
      (with-redefs [m/run-internal! (recording log #{set-rc})]
        (is (thrown-with-msg? clojure.lang.ExceptionInfo #"failed: SET"
                              (m/set-isolation! (handle true) 2 true))))
      (is (= ["COMMIT" set-rc "BEGIN"] @log))))
  (testing "when SET and BEGIN both fail, SET's error wins"
    (with-redefs [m/run-internal! (recording (atom []) #{set-rc "BEGIN"})]
      (is (thrown-with-msg? clojure.lang.ExceptionInfo #"failed: SET"
                            (m/set-isolation! (handle true) 2 true)))))
  (testing "when only BEGIN fails, its error is thrown"
    (with-redefs [m/run-internal! (recording (atom []) #{"BEGIN"})]
      (is (thrown-with-msg? clojure.lang.ExceptionInfo #"failed: BEGIN"
                            (m/set-isolation! (handle true) 2 true))))))

(deftest get-isolation-falls-back-to-tx-isolation
  (let [answer (fn [v] {:labels ["l"] :rows [[v]] :count 0 :insert-id 0})]
    (testing "MariaDB before 11.1 has no @@transaction_isolation"
      (with-redefs [m/run-internal! (fn [_ sql]
                                      (if (= sql "SELECT @@transaction_isolation")
                                        (throw (ex-info "Unknown system variable" {:errno 1193}))
                                        (answer "READ-COMMITTED")))]
        (is (= 2 (m/get-isolation (handle false))))))
    (testing "other errors aren't swallowed"
      (with-redefs [m/run-internal! (fn [_ _] (throw (ex-info "gone away" {:errno 2006})))]
        (is (thrown-with-msg? clojure.lang.ExceptionInfo #"gone away"
                              (m/get-isolation (handle false))))))
    (testing "an unknown level is an error naming the host"
      (with-redefs [m/run-internal! (fn [_ _] (answer "SNAPSHOT"))]
        (is (thrown-with-msg? clojure.lang.ExceptionInfo #"unknown transaction isolation level"
                              (m/get-isolation (handle false))))))))
