(ns phuttan.tls-db-test
  "TLS verification modes, the plugin dir override and timeouts. MySQL only:
  the mariadb image has no CA file to copy out."
  (:require [babashka.process :as process]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.test :refer [deftest is]]
            [phuttan.db-fixture :as db-fixture]
            [phuttan.ffi :as f]
            [phuttan.mysql :as m]))

(defn- ssl-cipher [h]
  (second (first (:rows (m/execute-any h "SHOW SESSION STATUS LIKE 'Ssl_cipher'" [])))))

(deftest tls-modes
  (let [cfg (db-fixture/config)
        mysql-ca (get-in cfg [:mysql :ca])
        other-ca (:other-ca cfg)
        ok? (fn [opts]
              (let [h (m/connect (apply db-fixture/spec :mysql (mapcat identity opts)))]
                (try (seq (ssl-cipher h)) (finally (m/close h)))))
        errno (fn [opts]
                (:errno (ex-data (try (m/connect (apply db-fixture/spec :mysql (mapcat identity opts))) nil
                                      (catch clojure.lang.ExceptionInfo e e)))))]
    (is (ok? {}) ":full with no CA connects over TLS on 127.0.0.1")
    (is (ok? {:ssl-ca mysql-ca}) ":full with the server's CA")
    (is (= 2026 (errno {:ssl-ca other-ca})) ":full refuses an unrelated CA")
    (if (f/tls-verify-exported?)
      (do (is (ok? {:ssl-ca mysql-ca :ssl-verify :ca-only}) ":ca-only with the server's CA (callback says yes)")
          (is (= 2026 (errno {:ssl-ca other-ca :ssl-verify :ca-only})) ":ca-only still checks the chain"))
      (is (thrown-with-msg? clojure.lang.ExceptionInfo #"ca-only isn't available"
                            (ok? {:ssl-ca mysql-ca :ssl-verify :ca-only}))
          ":ca-only is refused when the library can't run its callback"))
    (is (ok? {:ssl-ca other-ca :ssl-verify :none}) ":none skips verification even with a CA, as documented")))

(def ^:private silent-listener
  "A local TCP listener that accepts and never sends the MySQL greeting. The
  port is picked by the OS and read from the first line it prints."
  (str "import socket,time;s=socket.socket();s.bind(('127.0.0.1',0));s.listen(5);"
       "print(s.getsockname()[1],flush=True);time.sleep(30)"))

(deftest silent-server-times-out
  (let [p (process/process {:err :inherit} "python3" "-c" silent-listener)]
    (try
      (let [port (parse-long (.readLine (io/reader (:out p))))
            t0 (System/currentTimeMillis)
            e (try (m/connect {:dbtype "mysql" :host "127.0.0.1" :port port :user "x" :password "y"
                               :connect-timeout 2}) nil
                   (catch clojure.lang.ExceptionInfo e e))
            elapsed (- (System/currentTimeMillis) t0)]
        (println "silent listener connect elapsed ms:" elapsed)
        (is e)
        (is (<= 1500 elapsed 5999)))
      (finally (process/destroy p)))))

(deftest failed-option-set-throws
  (let [h (m/connect (db-fixture/spec :mysql))
        mp (#'m/mysql-ptr h)
        e (try (#'m/option! "bogus" (f/set-int-option! mp 99999 1) "h") nil
               (catch clojure.lang.ExceptionInfo e e))]
    (try
      (is e)
      (is (str/includes? (str (ex-message e)) "bogus"))
      (is (nil? (#'m/option! "ok" 0 "h")))
      (finally (m/close h)))))

(deftest missing-plugin-dir-is-named
  (let [cfg (db-fixture/config)
        r (process/shell {:out :string :err :string :continue true
                          :env (assoc (into {} (System/getenv))
                                      "PHUTTAN_PLUGIN_DIR" "/nonexistent-plugins")}
                         "jolt" "-A:test" "-e"
                         "(require 'phuttan.mysql 'phuttan.db-fixture) (phuttan.mysql/connect (phuttan.db-fixture/spec :mysql))")
        out (str (:out r) (:err r))]
    (println "plugin test output:" (str/replace out (:password cfg) "<pw>"))
    (is (not (zero? (:exit r))))
    (is (str/includes? out "/nonexistent-plugins"))
    (is (str/includes? out "PHUTTAN_PLUGIN_DIR"))
    (is (not (str/includes? out (:password cfg))))))
