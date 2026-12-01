(ns phuttan.db-fixture
  "Tests only: where the throwaway docker databases are. jolt test:db writes
  the EDN file that PHUTTAN_TEST_DB names."
  (:require [clojure.edn :as edn]))

(def servers [:mysql :mariadb])

(defn config
  "{:password s :mysql {:port p :ca path} :mariadb {:port p} :other-ca path}"
  []
  (let [path (System/getenv "PHUTTAN_TEST_DB")]
    (when (or (nil? path) (= "" path))
      (throw (ex-info "PHUTTAN_TEST_DB is unset; run jolt test:db" {})))
    (edn/read-string (slurp path))))

(defn spec
  "A phuttan spec map for the server, merged with the overrides."
  [server & {:as overrides}]
  (let [cfg (config)]
    (merge {:dbtype "mysql" :host "127.0.0.1" :port (get-in cfg [server :port])
            :user "root" :password (:password cfg) :dbname "phuttan"}
           overrides)))
