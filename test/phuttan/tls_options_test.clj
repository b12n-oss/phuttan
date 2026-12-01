(ns phuttan.tls-options-test
  "The TLS options each :ssl-verify mode sets, without a server. A libmariadb
  build picks its own defaults (Ubuntu 26.04's requires no TLS and checks no
  certificate), so :full and :ca-only must set both explicitly."
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is]]
            [jolt.ffi :as ffi]
            [phuttan.ffi :as f]
            [phuttan.mysql :as m]))

(def ^:private ssl-enforce 38)
(def ^:private ssl-verify-server-cert 21)
(def ^:private tls-verification-callback 7031)

(defn- options-set
  "Connects with spec up to mysql_real_connect, which is stopped, and answers
  [the int options set as {opt n}, the pointer options set, the message thrown]."
  [spec exported?]
  (let [ints (atom {}) ptrs (atom #{})]
    (with-redefs [f/ensure-loaded! (fn [] "/fake/libmariadb.so.3")
                  f/mysql_init (fn [_] (ffi/alloc 8))
                  f/mysql_close (fn [_] nil)
                  f/tls-verify-exported? (fn [] exported?)
                  f/set-int-option! (fn [_ opt n] (swap! ints assoc opt n) 0)
                  f/set-string-option! (fn [_ _ _] 0)
                  f/mysql_optionsv_ptr (fn [_ opt _] (swap! ptrs conj opt) 0)
                  f/mysql_real_connect (fn [& _] (throw (ex-info "stopped before connecting" {})))]
      (let [msg (try (m/connect spec) nil
                     (catch clojure.lang.ExceptionInfo e (ex-message e)))]
        [@ints @ptrs msg]))))

(def ^:private base {:dbtype "mysql" :host "db.example.invalid" :port 3306 :user "u"})

(deftest full-requires-tls-and-checks-the-certificate
  (let [[ints _ msg] (options-set base true)]
    (is (= 1 (get ints ssl-enforce)) "the default mode requires TLS")
    (is (= 1 (get ints ssl-verify-server-cert)) "and checks the certificate")
    (is (= "stopped before connecting" msg))))

(deftest ca-only-requires-tls-and-adds-the-callback
  (let [[ints ptrs] (options-set (assoc base :ssl-ca "/ca.pem" :ssl-verify :ca-only) true)]
    (is (= 1 (get ints ssl-enforce)))
    (is (= 1 (get ints ssl-verify-server-cert)))
    (is (contains? ptrs tls-verification-callback))))

(deftest ca-only-refused-without-the-verify-export
  (let [[ints ptrs msg] (options-set (assoc base :ssl-ca "/ca.pem" :ssl-verify :ca-only) false)]
    (is (str/includes? msg "ca-only isn't available with this libmariadb build"))
    (is (not (contains? ptrs tls-verification-callback)))
    (is (nil? (get ints ssl-enforce)) "refused before any TLS option is set")))

(deftest none-turns-the-check-off-only
  (let [[ints] (options-set (assoc base :ssl-verify :none) true)]
    (is (= 0 (get ints ssl-verify-server-cert)))
    (is (nil? (get ints ssl-enforce)))))
