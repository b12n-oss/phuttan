(ns phuttan.types
  "Decodes one text-protocol cell into a Jolt value, by the MySQL type code
  and charset number of its field. A nil cell is SQL NULL and decodes to nil."
  (:require [clojure.string :as str]))

(def ^:private binary-charset 63)

(defn- text [^bytes cell]
  (String. cell "UTF-8"))

(defn- integer [s]
  ;; parse-long returns nil past the Long range (BIGINT UNSIGNED).
  (or (parse-long s) (bigint s)))

(defn- zero-date?
  "True when the year is 0000, or the month or day is 00."
  [s]
  (when-let [m (re-matches #"(\d{4})-(\d{2})-(\d{2}).*" s)]
    (or (= "0000" (nth m 1)) (= "00" (nth m 2)) (= "00" (nth m 3)))))

(defn- parse-or-string
  "Runs parse on s. A zero date, or a date that doesn't exist (2026-02-30,
  which MySQL can send under ALLOW_INVALID_DATES), stays the string as received
  so one bad cell doesn't fail the whole row."
  [parse s]
  (if (zero-date? s)
    s
    (try (parse s)
         (catch Exception _ s))))

(defn- decode-date [s]
  (parse-or-string java.time.LocalDate/parse s))

(defn- decode-datetime [s]
  (parse-or-string #(java.time.LocalDateTime/parse (str/replace % " " "T")) s))

(defn- decode-time
  "LocalTime for a plain hh:mm:ss[.ffffff] under 24 hours. Negative or longer
  TIME values stay as the string."
  [s]
  (if-let [m (re-matches #"(\d{2}):\d{2}:\d{2}(\.\d+)?" s)]
    (if (< (parse-long (nth m 1)) 24)
      (java.time.LocalTime/parse s)
      s)
    s))

(defn- string-or-bytes [charsetnr ^bytes cell]
  (if (= binary-charset charsetnr) cell (text cell)))

(defn decode
  "Turns one cell into a value. field is the map {:type :length :flags
  :charsetnr} from the MYSQL_FIELD description. cell is the raw bytes, or nil."
  [{:keys [type length charsetnr]} cell]
  (when (some? cell)
    (case type
      1 (if (= 1 length)
          (not= "0" (text cell))
          (integer (text cell)))
      (2 3 8 9 13) (integer (text cell))
      (4 5) (parse-double (text cell))
      (0 246) (bigdec (text cell))
      10 (decode-date (text cell))
      (7 12) (decode-datetime (text cell))
      11 (decode-time (text cell))
      16 cell
      (245 247 248) (text cell)
      (15 249 250 251 252 253 254) (string-or-bytes charsetnr cell)
      6 nil
      cell)))
