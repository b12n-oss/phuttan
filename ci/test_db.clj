(ns test-db
  "Starts and removes the throwaway MySQL 8 and MariaDB 11 containers the
  database tests use. Docker picks the host ports (-p 127.0.0.1::3306) and
  they are read back with docker port. Run through jolt db:up and db:down."
  (:require [babashka.fs :as fs]
            [babashka.process :as process]
            [clojure.string :as str]))

(def ^:private password "phuttan-test")
(def ^:private containers ["phuttan-test-mysql" "phuttan-test-mariadb"])

(defn- sh
  "Runs a command quietly and returns {:exit :out :err}."
  [& args]
  (apply process/shell {:out :string :err :string :continue true} args))

(defn- sh! [& args]
  (let [r (apply sh args)]
    (when-not (zero? (:exit r))
      (throw (ex-info (str "failed: " (first args) " " (second args) ": " (str/trim (str (:err r)))) {})))
    r))

(defn- remove-containers! []
  (doseq [c containers] (sh "docker" "rm" "-f" "-v" c)))

(defn- host-port [name]
  (let [out (str/trim (:out (sh! "docker" "port" name "3306/tcp")))]
    (parse-long (last (str/split (first (str/split-lines out)) #":")))))

(defn- wait-until! [what secs pred]
  (loop [n 0]
    (cond (pred) nil
          (>= n secs) (throw (ex-info (str "timed out waiting for " what) {}))
          :else (do (Thread/sleep 1000) (recur (inc n))))))

(defn- up* []
  (fs/create-dirs "target")
  (remove-containers!)
  (sh! "docker" "run" "-d" "--name" "phuttan-test-mysql"
       "-e" (str "MYSQL_ROOT_PASSWORD=" password) "-e" "MYSQL_DATABASE=phuttan"
       "-p" "127.0.0.1::3306" "mysql:8.0")
  (sh! "docker" "run" "-d" "--name" "phuttan-test-mariadb"
       "-e" (str "MARIADB_ROOT_PASSWORD=" password) "-e" "MARIADB_DATABASE=phuttan"
       "-p" "127.0.0.1::3306" "mariadb:11")
  (let [mysql-port (host-port "phuttan-test-mysql")
        mariadb-port (host-port "phuttan-test-mariadb")]
    (wait-until! "mysql" 120
                 (fn [] (zero? (:exit (sh "docker" "exec" "phuttan-test-mysql" "mysqladmin" "ping"
                                          "-h127.0.0.1" "-uroot" (str "-p" password) "--silent")))))
    (wait-until! "mariadb" 120
                 (fn [] (zero? (:exit (sh "docker" "exec" "phuttan-test-mariadb" "healthcheck.sh"
                                          "--connect" "--innodb_initialized")))))
    (sh! "docker" "cp" "phuttan-test-mysql:/var/lib/mysql/ca.pem" "target/mysql-ca.pem")
    (sh! "openssl" "req" "-x509" "-newkey" "rsa:2048" "-nodes" "-keyout" "target/other-ca.key"
         "-out" "target/other-ca.pem" "-days" "1" "-subj" "/CN=phuttan-unrelated-ca")
    (spit "target/test-db.edn"
          (pr-str {:password password
                   :mysql {:port mysql-port :ca (str (fs/absolutize "target/mysql-ca.pem"))}
                   :mariadb {:port mariadb-port}
                   :other-ca (str (fs/absolutize "target/other-ca.pem"))}))
    (println (str "mysql on 127.0.0.1:" mysql-port ", mariadb on 127.0.0.1:" mariadb-port))))

(defn down []
  (remove-containers!)
  (doseq [f (cons "target/test-db.edn" (cons "target/mysql-ca.pem" (map str (fs/glob "target" "other-ca.*"))))]
    (fs/delete-if-exists f)))

(defn up
  "up*, and when it fails partway, down before rethrowing so nothing leaks."
  []
  (try (up*)
       (catch Throwable e
         (try (down)
              (catch Throwable d
                (binding [*out* *err*]
                  (println "test-db: cleanup also failed:" (ex-message d)))))
         (throw e))))

(defn -main [& args]
  (case (first args)
    "up" (up)
    "down" (down)
    (do (println "usage: jolt -A:ci -m test-db up|down")
        (System/exit 1))))
