(ns phuttan.spec-test
  (:require [clojure.test :refer [deftest is]]
            [clojure.string]
            [phuttan.spec]))

(def secret "p@ss:w/rd%#")

(deftest uri-forms
  (is (= {:host "db.example" :port 3307 :user "u" :password secret :dbname "app" :read-only true :ssl-verify :full}
         (phuttan.spec/parse "mysql://u:p%40ss%3Aw%2Frd%25%23@db.example:3307/app?read-only=true")))
  (is (= {:host "127.0.0.1" :port 3306 :read-only false :ssl-verify :full} (phuttan.spec/parse "mariadb://127.0.0.1")))
  (is (= "h" (:host (phuttan.spec/parse "jdbc:mysql://h/app"))))
  (is (= "::1" (:host (phuttan.spec/parse "mysql://[::1]:3306/app"))))
  (is (= {:ssl-ca "/x/ca.pem" :ssl-verify :ca-only :connect-timeout 5}
         (select-keys (phuttan.spec/parse "mysql://h/app?ssl-ca=%2Fx%2Fca.pem&ssl-verify=ca-only&connect-timeout=5")
                      [:ssl-ca :ssl-verify :connect-timeout]))))

(deftest map-forms
  (is (= {:host "h" :port 3306 :user "u" :password "pw" :dbname "app" :read-only true :ssl-verify :full}
         (phuttan.spec/parse {:dbtype "mysql" :host "h" :user "u" :password "pw" :dbname "app" :read-only true})))
  (is (= {:host "h" :port 3310 :dbname "app" :user "u" :read-only false :ssl-verify :full}
         (phuttan.spec/parse {:subprotocol "mysql" :subname "//h:3310/app?user=u"})))
  (is (= "app" (:dbname (phuttan.spec/parse {:vendor "MariaDB" :name "app"}))))
  (is (= 4000 (:port (phuttan.spec/parse {:subprotocol "mysql" :subname "//h:3310/app" :port 4000})))))

(deftest refusals-never-echo-the-input
  (doseq [bad [(str "mysql://u:" "p%40ss%3Aw%2Frd%25%23" "@h:99999/app")
               "mysql://u:p%40ss%3Aw%2Frd%25%23@h/app?bogus=p%40ss"
               "mysql://u:p%40ss%3Aw%2Frd%25%23@h/app?ssl-verify=ca-only"
               {:dbtype "mysql" :password secret :port "x"}
               {:dbtype "postgresql" :password secret}]]
    (let [e (try (phuttan.spec/parse bad) nil (catch clojure.lang.ExceptionInfo e e))]
      (is e (pr-str (if (map? bad) (dissoc bad :password) "uri")))
      (is (not (clojure.string/includes? (str (ex-message e) (pr-str (ex-data e))) "p@ss")))
      (is (not (clojure.string/includes? (str (ex-message e) (pr-str (ex-data e))) "p%40ss"))))))

(deftest describe-omits-the-password
  (let [p (phuttan.spec/parse "mysql://u:p%40ss%3Aw%2Frd%25%23@db.example:3307/app")]
    (is (= "u@db.example:3307/app" (phuttan.spec/describe p)))
    (is (= "127.0.0.1:3306" (phuttan.spec/describe (phuttan.spec/parse "mysql://127.0.0.1"))))))

(deftest malformed-escapes-and-extras
  (let [e (try (phuttan.spec/parse "mysql://u:pw%zz@h/app") nil (catch clojure.lang.ExceptionInfo e e))]
    (is e)
    (is (not (clojure.string/includes? (str (ex-message e) (pr-str (ex-data e))) "pw"))))
  (is (= "é+" (:password (phuttan.spec/parse "mysql://u:%C3%A9+@h"))))
  (is (= "localhost" (:host (phuttan.spec/parse "mysql://localhost"))))
  (is (= 7 (:read-timeout (phuttan.spec/parse {:dbtype "mysql" :read-timeout 7}))))
  (is (= :none (:ssl-verify (phuttan.spec/parse {:dbtype "mysql" :ssl-verify "none"}))))
  (is (= {:host "127.0.0.1" :port 3306 :read-only false :ssl-verify :full}
         (phuttan.spec/parse {:classname "x" :foo 1}))))

(defn- thrown [spec]
  (try (phuttan.spec/parse spec) nil (catch clojure.lang.ExceptionInfo e e)))

(defn- leaks? [e & needles]
  (let [t (str (ex-message e) (pr-str (ex-data e)))]
    (boolean (some #(clojure.string/includes? t %) needles))))

(deftest fix-round-1
  (doseq [bad ["mysql://u:pa?ss@h/app" "mysql://u:pa?hunter2"]]
    (let [e (thrown bad)]
      (is e bad)
      (is (not (leaks? e "u:pa" "ss@h" "hunter2" "app")) bad)))
  (let [msg (str "Unknown connection parameter; accepted: user, password, read-only, ssl-ca, "
                 "ssl-verify, connect-timeout, read-timeout, write-timeout")]
    (doseq [bad ["mysql://h/app?Bad_Key=1" "mysql://h/app?bogus=1" "mysql://h/app?hunter-two"]]
      (is (= msg (ex-message (thrown bad))) bad))
    (let [e (thrown "mysql://h/app?user=u&password=ab&cd=ef")]
      (is (= msg (ex-message e)))
      (is (not (leaks? e "cd" "ef" "ab")))))
  (let [e (thrown "mysql://u:123/x@h")]
    (is e)
    (is (= :uri (:field (ex-data e))))
    (is (not (leaks? e "123" "x@h"))))
  (doseq [[bad f] [["mysql:///db" :host] ["mysql://u:p@/db" :host] ["mysql://h:/db" :port]]]
    (let [e (thrown bad)]
      (is e bad)
      (is (= f (:field (ex-data e))) bad)))
  (is (= "127.0.0.1" (:host (phuttan.spec/parse {:dbtype "mysql" :user "u"}))))
  (doseq [k [:password :user]]
    (let [e (thrown {:dbtype "mysql" k 123})]
      (is e)
      (is (= k (:field (ex-data e))))
      (is (not (leaks? e "123")))))
  (is (every? keyword? [(:field (ex-data (thrown "mysql://u:pw%zz@h")))]))
  (is (= "u@[::1]:3306/db" (phuttan.spec/describe (phuttan.spec/parse "mysql://u@[::1]/db")))))

(deftest fix-round-2
  (let [e (thrown {:subprotocol "mysql" :subname "//u:123/x@h"})]
    (is e)
    (is (= :uri (:field (ex-data e))))
    (is (not (leaks? e "123" "x@h"))))
  (is (= "h" (:host (phuttan.spec/parse {:subprotocol "mysql" :subname "//h:3310/app?user=u"})))))
