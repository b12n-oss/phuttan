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

(defn- bad-into?
  "True when some INTO is not followed by a user variable (@) or a plain word
  other than OUTFILE and DUMPFILE. Anything odd after INTO counts as bad, since
  a non-ASCII space may be whitespace to the server."
  [s toks]
  (boolean
   (some (fn [[a b]]
           (and (= "INTO" (word s a))
                (not (or (and (= :other (:kind b)) (= "@" (sql/token-text s b)))
                         (and (= :word (:kind b))
                              (not (contains? #{"OUTFILE" "DUMPFILE"} (word s b))))))))
         (partition 2 1 nil toks))))

(defn- skip-parens [toks]
  (drop-while #(= :lparen (:kind %)) toks))

(defn- skip-group
  "toks start at a (. Returns the tokens after the matching ), or nil."
  [toks]
  (when (= :lparen (:kind (first toks)))
    (loop [ts (rest toks) depth 1]
      (cond
        (zero? depth) ts
        (empty? ts) nil
        :else (recur (rest ts)
                     (case (:kind (first ts))
                       :lparen (inc depth)
                       :rparen (dec depth)
                       depth))))))

(defn- cte-rest
  "The tokens after a WITH [RECURSIVE] name [(cols)] AS (body) {, ...} list,
  or nil when the list is malformed."
  [s toks]
  (loop [ts (if (= "RECURSIVE" (word s (first toks))) (rest toks) toks)]
    (when (contains? #{:word :ident} (:kind (first ts)))
      (let [ts (rest ts)
            ts (if (= :lparen (:kind (first ts))) (skip-group ts) ts)]
        (when (and ts (= "AS" (word s (first ts))))
          (when-let [ts (skip-group (rest ts))]
            (if (and (= :other (:kind (first ts))) (= "," (sql/token-text s (first ts))))
              (recur (rest ts))
              ts)))))))

(defn- with-ok? [s toks]
  (let [after (cte-rest s (rest toks))
        inner (skip-parens after)]
    (and (some? after)
         (seq after)
         (= "SELECT" (word s (first inner)))
         (not (bad-into? s toks)))))

(defn- skip-explain-options
  "Drops ANALYZE, EXTENDED, PARTITIONS, FORMAT = x and INTO @name from the front."
  [s toks]
  (loop [ts toks]
    (let [w (word s (first ts))]
      (cond
        (contains? #{"ANALYZE" "EXTENDED" "PARTITIONS"} w) (recur (rest ts))
        (and (= "FORMAT" w) (= "=" (some->> (second ts) (sql/token-text s)))) (recur (drop 3 ts))
        (and (= "INTO" w)
             (= :other (:kind (second ts)))
             (= "@" (sql/token-text s (second ts)))
             (contains? #{:word :ident :string} (:kind (nth ts 2 nil))))
        (recur (drop 3 ts))
        :else ts))))

(defn- rollback-to? [s toks]
  (let [ts (if (= "WORK" (word s (first toks))) (rest toks) toks)
        name? #(contains? #{:word :ident} (:kind %))]
    (and (= "TO" (word s (first ts)))
         (let [r (rest ts)]
           (or (and (= 1 (count r)) (name? (first r)))
               (and (= 2 (count r)) (= "SAVEPOINT" (word s (first r))) (name? (second r))))))))

(declare refusal)

(defn- name-tok? [kinds t] (contains? kinds (:kind t)))

(defn- explain-refusal
  "EXPLAIN, DESCRIBE and DESC take a statement, FOR CONNECTION n, FOR SCHEMA s
  and a statement, or a table with an optional column. Anything else refuses,
  since an unknown form might carry a statement the check never sees."
  [s toks]
  (let [ts (skip-explain-options s toks)
        t (first ts)
        w (word s t)]
    (cond
      (or (= :lparen (:kind t))
          (contains? #{"SELECT" "WITH" "TABLE" "UPDATE" "DELETE" "INSERT" "REPLACE"} w))
      (refusal s ts)

      (and (= "FOR" w) (= "CONNECTION" (word s (second ts))))
      (when-not (and (= 3 (count (take 4 ts)))
                     (some? (re-matches #"\d+" (or (some->> (nth ts 2) (sql/token-text s)) ""))))
        "EXPLAIN")

      (and (= "FOR" w) (= "SCHEMA" (word s (second ts)))
           (name-tok? #{:word :ident :string} (nth ts 2 nil))
           (seq (drop 3 ts)))
      (explain-refusal s (drop 3 ts))

      (= "FOR" w) "EXPLAIN"

      ;; a table (name or name.name), then at most one column
      (and (name-tok? #{:word :ident} t)
           (let [dot? (and (= :other (:kind (second ts)))
                           (= "." (sql/token-text s (second ts)))
                           (name-tok? #{:word :ident} (nth ts 2 nil)))
                 more (if dot? (drop 3 ts) (rest ts))]
             (and (<= (count more) 1)
                  (every? #(name-tok? #{:word :ident :string} %) more))))
      nil

      :else "EXPLAIN")))

(defn- refusal
  "The keyword to report when toks (one statement, comments dropped) may not
  run read-only, or nil when it may."
  [s toks]
  (let [t (first toks)
        w (word s t)
        more (rest toks)
        refuse (fn [ok?] (when-not ok? (or w "NON-KEYWORD")))]
    (cond
      (nil? t) "EMPTY"

      (= :lparen (:kind t))
      (let [inner (skip-parens toks)]
        (when-not (and (= "SELECT" (word s (first inner))) (not (bad-into? s toks)))
          "NON-KEYWORD"))

      (= "SELECT" w) (refuse (not (bad-into? s toks)))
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
      :else (or w "NON-KEYWORD"))))

(defn- kw-of
  "The refused keyword for sql, or nil when it is allowed."
  [sql backslash-escapes?]
  (let [all (sql/scan sql {:backslash-escapes? backslash-escapes?})]
    (cond
      (some #(= :exec-comment (:kind %)) all) "/*!"
      (some :unterminated all) "UNTERMINATED"
      :else
      (let [toks (remove #(= :comment (:kind %)) all)
            [stmt after] (split-with #(not= :semicolon (:kind %)) toks)]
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
