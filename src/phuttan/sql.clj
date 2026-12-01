(ns phuttan.sql
  "A linear SQL tokenizer. It finds where strings, identifiers and comments
  start and end, so a `?` inside one is never taken for a placeholder.")

(defn- word-char? [c]
  (or (and (>= c 97) (<= c 122))
      (and (>= c 65) (<= c 90))
      (and (>= c 48) (<= c 57))
      (= c 95)
      (= c 36)))

(defn- space-or-control?
  "Whitespace or a control character."
  [c]
  (or (<= c 32) (= c 127)))

(defn- scan-quoted
  "End index (exclusive) of the quoted run opening at i, plus whether it was
  terminated: [end terminated?]."
  [^String s n i q backslash?]
  (loop [j (inc i)]
    (if (>= j n)
      [n false]
      (let [c (int (.charAt s j))]
        (cond
          (and backslash? (= c 92)) (recur (+ j 2))
          (= c q) (if (and (< (inc j) n) (= (int (.charAt s (inc j))) q))
                    (recur (+ j 2))
                    [(inc j) true])
          :else (recur (inc j)))))))

(defn- block-comment-end
  "End index (exclusive) of the block comment whose body starts at i, or n."
  [^String s n i]
  (loop [j i]
    (cond
      (>= (inc j) n) n
      (and (= (int (.charAt s j)) 42) (= (int (.charAt s (inc j))) 47)) (+ j 2)
      :else (recur (inc j)))))

(defn- line-end [^String s n i]
  (loop [j i]
    (if (or (>= j n) (= (int (.charAt s j)) 10)) j (recur (inc j)))))

(defn scan
  "Tokens of sql as a vector of {:kind k :start i :end j}, whitespace dropped.
  Kinds: :word :string :ident :placeholder :semicolon :lparen :rparen :comment
  :exec-comment :other. An unterminated string carries :unterminated true.
  Options: :backslash-escapes? (default true), false for NO_BACKSLASH_ESCAPES."
  ([sql] (scan sql {}))
  ([^String sql opts]
   (let [backslash? (get opts :backslash-escapes? true)
         n (.length sql)]
     (loop [i 0 out []]
       (if (>= i n)
         out
         (let [c (int (.charAt sql i))
               nxt (if (< (inc i) n) (int (.charAt sql (inc i))) -1)
               tok (fn [kind end] {:kind kind :start i :end end})]
           (cond
             (<= c 32) (recur (inc i) out)

             (word-char? c)
             (let [e (loop [j (inc i)]
                       (if (and (< j n) (word-char? (int (.charAt sql j)))) (recur (inc j)) j))]
               (recur e (conj out (tok :word e))))

             (or (= c 39) (= c 34))
             (let [[e ok?] (scan-quoted sql n i c backslash?)]
               (recur e (conj out (if ok? (tok :string e) (assoc (tok :string e) :unterminated true)))))

             (= c 96)
             (let [[e _] (scan-quoted sql n i 96 false)]
               (recur e (conj out (tok :ident e))))

             (= c 63) (recur (inc i) (conj out (tok :placeholder (inc i))))
             (= c 59) (recur (inc i) (conj out (tok :semicolon (inc i))))
             (= c 40) (recur (inc i) (conj out (tok :lparen (inc i))))
             (= c 41) (recur (inc i) (conj out (tok :rparen (inc i))))

             (and (= c 45) (= nxt 45)
                  (or (>= (+ i 2) n) (space-or-control? (int (.charAt sql (+ i 2))))))
             (let [e (line-end sql n i)]
               (recur e (conj out (tok :comment e))))

             (= c 35)
             (let [e (line-end sql n i)]
               (recur e (conj out (tok :comment e))))

             (and (= c 47) (= nxt 42))
             (let [exec? (or (and (< (+ i 2) n) (= (int (.charAt sql (+ i 2))) 33))
                             (and (< (+ i 3) n)
                                  (= (int (.charAt sql (+ i 2))) 77)
                                  (= (int (.charAt sql (+ i 3))) 33)))
                   e (block-comment-end sql n (+ i 2))]
               (recur e (conj out (tok (if exec? :exec-comment :comment) e))))

             :else (recur (inc i) (conj out (tok :other (inc i)))))))))))

(defn token-text
  "The text of tok in sql."
  [^String sql tok]
  (subs sql (:start tok) (:end tok)))
