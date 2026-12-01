(ns phuttan.test-runner
  "Runs the tests: jolt test runs every *_test.clj under test/ except the
  *_db_test.clj ones, jolt test --db runs only those, and jolt test NS ...
  runs only the namespaces named."
  (:require [babashka.fs :as fs]
            [clojure.string :as str]
            [clojure.test :as t]))

(defn test-nses
  "The ns symbol of every **_test.clj file under root, sorted. Files ending in
  _db_test.clj are left out unless db? is true, which keeps only them."
  [root db?]
  (->> (fs/glob root "**_test.clj")
       (filter (fn [p] (= (boolean db?) (str/ends-with? (str p) "_db_test.clj"))))
       (map (fn [p]
              (-> (str (fs/relativize root p))
                  (str/replace #"\.clj$" "")
                  (str/replace "/" ".")
                  (str/replace "_" "-")
                  symbol)))
       sort))

(defn missing-nses
  "The nses that still don't exist after their files loaded. A file whose ns
  form doesn't match its name loads cleanly, and Jolt's run-tests on a missing
  ns answers zero tests rather than throwing, so without this check the file's
  tests would be skipped silently."
  [nses]
  (remove find-ns nses))

(defn- run-nses [nses]
  (apply require nses)
  (when-let [missing (seq (missing-nses nses))]
    (doseq [n missing]
      (println (str "test-runner: no namespace " n " after loading its file (does the ns form match the file name?)")))
    (System/exit 1))
  (let [{:keys [test pass fail error]} (apply t/run-tests nses)]
    (println (str "\nSUMMARY: " test " tests, " (+ pass fail error) " assertions, "
                  fail " failures, " error " errors"))
    (System/exit (if (pos? (+ fail error)) 1 0))))

(defn -main [& args]
  (let [db? (= "--db" (first args))
        _ (when (and db? (str/blank? (System/getenv "PHUTTAN_TEST_DB")))
            (println "PHUTTAN_TEST_DB is unset; run jolt test:db")
            (System/exit 1))
        ns-names (if db? (rest args) args)
        nses (if (seq ns-names) (map symbol ns-names) (test-nses "test" db?))]
    (if (empty? nses)
      (println "\nSUMMARY: 0 tests, 0 assertions, 0 failures, 0 errors (no test namespaces yet)")
      (run-nses nses))))
