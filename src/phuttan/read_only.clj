(ns phuttan.read-only
  "The read-only statement check: decides whether a SQL statement may be sent
  on a read-only connection. It is a deny-by-default allowlist over the first
  keyword, not a parser. A refusal names the keyword and never the SQL."
  (:require [clojure.string :as str]
            [phuttan.error :refer [sql-error!]]
            [phuttan.sql :as sql]))

(defn- word
  "The upper-cased text of tok when it is a :word, else nil."
  [s tok]
  (when (= :word (:kind tok))
    (str/upper-case (sql/token-text s tok))))

(defn- words-only?
  "True when every token is a :word whose upper-case text is in allowed."
  [s allowed toks]
  (every? #(contains? allowed (word s %)) toks))

(defn- into-file?
  "True when the word INTO is directly followed by OUTFILE or DUMPFILE."
  [s toks]
  (boolean
   (some (fn [[a b]]
           (and (= "INTO" (word s a))
                (contains? #{"OUTFILE" "DUMPFILE"} (word s b))))
         (partition 2 1 toks))))

(defn- skip-parens [toks]
  (drop-while #(= :lparen (:kind %)) toks))

(defn- with-ok? [s toks]
  (let [dml #{"UPDATE" "DELETE" "INSERT" "REPLACE"}
        step (fn [[depth bad?] t]
               (case (:kind t)
                 :lparen [(inc depth) bad?]
                 :rparen [(dec depth) bad?]
                 [depth (or bad? (and (zero? depth) (contains? dml (word s t))))]))
        [_ dml-at-top?] (reduce step [0 false] toks)]
    (and (boolean (some #(= "SELECT" (word s %)) toks))
         (not dml-at-top?)
         (not (into-file? s toks)))))

(defn- skip-explain-options
  "Drops ANALYZE, EXTENDED, PARTITIONS and FORMAT = x from the front."
  [s toks]
  (loop [ts toks]
    (let [w (word s (first ts))]
      (cond
        (contains? #{"ANALYZE" "EXTENDED" "PARTITIONS"} w) (recur (rest ts))
        (and (= "FORMAT" w) (= "=" (some->> (second ts) (sql/token-text s)))) (recur (drop 3 ts))
        :else ts))))

(defn- rollback-to? [s toks]
  (let [ts (if (= "WORK" (word s (first toks))) (rest toks) toks)
        name? #(contains? #{:word :ident} (:kind %))]
    (and (= "TO" (word s (first ts)))
         (let [r (rest ts)]
           (or (and (= 1 (count r)) (name? (first r)))
               (and (= 2 (count r)) (= "SAVEPOINT" (word s (first r))) (name? (second r))))))))

(declare refusal)

(defn- explain-refusal [s toks]
  (let [ts (skip-explain-options s toks)
        t (first ts)
        w (word s t)]
    (cond
      (or (= :lparen (:kind t))
          (contains? #{"SELECT" "WITH" "TABLE" "UPDATE" "DELETE" "INSERT" "REPLACE"} w))
      (refusal s ts)
      :else nil)))

(defn- refusal
  "The keyword to report when toks (one statement, comments dropped) may not
  run read-only, or nil when it may."
  [s toks]
  (let [t (first toks)
        w (word s t)
        more (rest toks)
        refuse (fn [ok?] (when-not ok? (or w (sql/token-text s t))))]
    (cond
      (nil? t) "EMPTY"

      (= :lparen (:kind t))
      (let [inner (skip-parens toks)]
        (when-not (and (= "SELECT" (word s (first inner))) (not (into-file? s toks)))
          (sql/token-text s t)))

      (= "SELECT" w) (refuse (not (into-file? s toks)))
      (= "WITH" w) (refuse (with-ok? s toks))
      (= "SHOW" w) nil
      (contains? #{"EXPLAIN" "DESCRIBE" "DESC"} w) (explain-refusal s more)
      (= "BEGIN" w) (refuse (or (empty? more)
                                (and (= 1 (count more)) (= "WORK" (word s (first more))))))
      (= "START" w) (refuse (and (= "TRANSACTION" (word s (first more)))
                                 (every? #(or (= "," (sql/token-text s %))
                                              (contains? #{"READ" "ONLY" "WITH" "CONSISTENT" "SNAPSHOT"} (word s %)))
                                         (rest more))))
      (= "COMMIT" w) (refuse (words-only? s #{"WORK" "AND" "NO" "CHAIN" "RELEASE"} more))
      (= "ROLLBACK" w) (refuse (or (words-only? s #{"WORK" "AND" "NO" "CHAIN" "RELEASE"} more)
                                   (rollback-to? s more)))
      (= "SAVEPOINT" w) (refuse (and (= 1 (count more))
                                     (contains? #{:word :ident} (:kind (first more)))))
      (and (= "RELEASE" w) (= "SAVEPOINT" (word s (first more))))
      (refuse (and (= 2 (count more))
                   (contains? #{:word :ident} (:kind (second more)))))
      :else (or w (sql/token-text s t)))))

(defn- kw-of
  "The refused keyword for sql, or nil when it is allowed."
  [sql backslash-escapes?]
  (let [toks (into [] (remove #(= :comment (:kind %)))
                   (sql/scan sql {:backslash-escapes? backslash-escapes?}))]
    (if (some #(= :exec-comment (:kind %)) toks)
      "/*!"
      (let [[stmt after] (split-with #(not= :semicolon (:kind %)) toks)]
        (if (seq (rest after))
          "MULTIPLE"
          (refusal sql (vec stmt)))))))

(defn check!
  "Returns nil when sql may run on a read-only connection, else throws a
  sql-error with :phuttan/refused set to the keyword. The message never
  carries the SQL."
  [sql backslash-escapes?]
  (when-let [kw (kw-of sql backslash-escapes?)]
    (sql-error! (str "read-only connection: refused a " kw " statement")
                {:phuttan/refused kw})))

(defn allowed?
  "True when sql may run on a read-only connection."
  [sql backslash-escapes?]
  (nil? (kw-of sql backslash-escapes?)))
