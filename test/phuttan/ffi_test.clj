(ns phuttan.ffi-test
  "Unit tests for phuttan.ffi that never load libmariadb in the test process:
  each one runs jolt in a subprocess with a library path that doesn't exist."
  (:require [babashka.process :as process]
            [clojure.string :as str]
            [clojure.test :refer [deftest is]]))

(defn- jolt-eval [expr]
  (process/shell {:out :string :err :string :continue true
                  :env (assoc (into {} (System/getenv))
                              "PHUTTAN_LIBMARIADB" "/nonexistent/libmariadb.dylib")}
                 "jolt" "-A:test" "-e" expr))

(deftest bad-env-path-is-named
  (let [r (jolt-eval "(require 'phuttan.ffi) (phuttan.ffi/ensure-loaded!)")]
    (is (not (zero? (:exit r))))
    (is (str/includes? (str (:out r) (:err r)) "PHUTTAN_LIBMARIADB"))))

(deftest bad-env-path-carries-the-dlopen-cause
  (let [r (jolt-eval "(require 'phuttan.ffi) (phuttan.ffi/ensure-loaded!)")]
    (is (str/includes? (str (:out r) (:err r)) "cannot load /nonexistent/libmariadb.dylib"))
    (is (str/includes? (str (:out r) (:err r)) "load-library"))))

(deftest requiring-does-not-load
  (let [r (jolt-eval "(require 'phuttan.ffi) (println :loaded-ns)")]
    (is (zero? (:exit r)))
    (is (str/includes? (:out r) ":loaded-ns"))))
