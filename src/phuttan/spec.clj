(ns phuttan.spec
  "Connection specs: a mysql:// or mariadb:// URI, or a next.jdbc / clojure.jdbc
  map, becomes one normalized map. Nothing thrown from here holds the input
  string, the userinfo or the password."
  (:require [clojure.string :as str]
            [phuttan.error :refer [sql-error!]]))

(def ^:private query-keys
  #{"user" "password" "read-only" "ssl-ca" "ssl-verify"
    "connect-timeout" "read-timeout" "write-timeout"})

(defn- hex-val [c]
  (let [i (Character/digit (char c) 16)]
    (when (<= 0 i) i)))

(defn- decode
  "Percent-decode s as UTF-8. `+` stays a plus. A bad escape names `field`
  (a keyword)."
  [s field]
  (if-not (str/includes? s "%")
    s
    (let [bs (.getBytes ^String s "UTF-8")
          n (alength bs)
          out (java.io.ByteArrayOutputStream.)]
      (loop [i 0]
        (when (< i n)
          (let [b (aget bs i)]
            (if (= b 37)
              (let [h (when (< (+ i 2) n) (hex-val (bit-and (aget bs (+ i 1)) 0xFF)))
                    l (when (< (+ i 2) n) (hex-val (bit-and (aget bs (+ i 2)) 0xFF)))]
                (when-not (and h l)
                  (sql-error! (str "Malformed percent escape in " (name field)) {:field field}))
                (.write out (int (+ (* 16 h) l)))
                (recur (+ i 3)))
              (do (.write out (int (bit-and b 0xFF)))
                  (recur (inc i)))))))
      (String. (.toByteArray out) "UTF-8"))))

(defn- bad! [field]
  (sql-error! (str "Invalid connection option " (name field)) {:field field}))

(defn- parse-port [v field]
  (let [n (cond (integer? v) v
                (string? v) (parse-long v))]
    (if (and n (<= 1 n 65535)) (int n) (bad! field))))

(defn- parse-timeout [v field]
  (let [n (cond (integer? v) v
                (string? v) (parse-long v))]
    (if (and n (pos? n)) (int n) (bad! field))))

(defn- parse-bool [v field]
  (cond (boolean? v) v
        (= v "true") true
        (= v "false") false
        :else (bad! field)))

(defn- parse-verify [v field]
  (let [k (cond (keyword? v) (name v) (string? v) v)]
    (case k
      "full" :full
      "ca-only" :ca-only
      "none" :none
      (bad! field))))

(defn- parse-query [q]
  (reduce (fn [m pair]
            (if (str/blank? pair)
              m
              (let [i (.indexOf ^String pair "=")
                    k (if (neg? i) pair (subs pair 0 i))
                    v (if (neg? i) "" (subs pair (inc i)))]
                (when-not (contains? query-keys k)
                  ;; the key may hold a misplaced password tail, so it is never echoed
                  (sql-error! (str "Unknown connection parameter; accepted: "
                                   (str/join ", " ["user" "password" "read-only" "ssl-ca" "ssl-verify"
                                                   "connect-timeout" "read-timeout" "write-timeout"]))
                              {:field :query}))
                (assoc m (keyword k) (decode v :query)))))
          {}
          (str/split q #"&")))

(defn- parse-rest
  "Parse [user[:password]@]host[:port][/dbname][?k=v&...] into raw (string)
  fields. Does not coerce."
  [s strict?]
  (let [qi (.indexOf ^String s "?")
        [pre q] (if (neg? qi) [s nil] [(subs s 0 qi) (subs s (inc qi))])
        si (.indexOf ^String pre "/")
        [auth path] (if (neg? si) [pre nil] [(subs pre 0 si) (subs pre (inc si))])
        ai (.lastIndexOf ^String auth "@")
        [userinfo hostport] (if (neg? ai) [nil auth] [(subs auth 0 ai) (subs auth (inc ai))])
        ci (when userinfo (.indexOf ^String userinfo ":"))
        user (when (and userinfo (seq (if (and ci (<= 0 ci)) (subs userinfo 0 ci) userinfo)))
               (decode (if (<= 0 ci) (subs userinfo 0 ci) userinfo) :user))
        password (when (and ci (<= 0 ci))
                   (decode (subs userinfo (inc ci)) :password))
        [host port] (if (str/starts-with? hostport "[")
                      (let [e (.indexOf ^String hostport "]")]
                        (when (neg? e) (sql-error! "Invalid host" {:field :host}))
                        (let [tail (subs hostport (inc e))]
                          (when-not (or (= tail "") (str/starts-with? tail ":"))
                            (sql-error! "Invalid host" {:field :host}))
                          [(subs hostport 1 e) (when (seq tail) (subs tail 1))]))
                      (let [i (.indexOf ^String hostport ":")]
                        (if (neg? i) [hostport nil] [(subs hostport 0 i) (subs hostport (inc i))])))
        dbname (when (seq path) (decode path :dbname))]
    (when strict?
      (when (empty? host) (sql-error! "The connection URI has no host" {:field :host}))
      (when (and port (empty? port)) (sql-error! "The connection URI has an empty port" {:field :port})))
    (merge (parse-query (or q ""))
           (cond-> {}
             (seq host) (assoc :host host)
             (seq port) (assoc :port port)
             user (assoc :user user)
             password (assoc :password password)
             dbname (assoc :dbname dbname)))))

(defn- vendor-ok? [v]
  (contains? #{"mysql" "mariadb"} (str/lower-case (if (keyword? v) (name v) (str v)))))

(defn- check-no-raw-at!
  "Refuse a raw @ after the authority: it means an unencoded @, / or ? in the
  password, and parsing on would send it to the wrong host."
  [s]
  (let [ei (count (take-while #(not (contains? #{\/ \?} %)) s))]
    (when (str/includes? (subs s ei) "@")
      (sql-error! (str "The connection URI has an @ after the host; percent-encode "
                       "the user and password (@ is %40)")
                  {:field :uri}))))

(defn- uri->raw [s]
  (let [s (if (str/starts-with? s "jdbc:") (subs s 5) s)
        rest* (cond (str/starts-with? s "mysql://") (subs s 8)
                    (str/starts-with? s "mariadb://") (subs s 10)
                    :else (sql-error! "Connection URI must start with mysql:// or mariadb://"
                                      {:field :scheme}))]
    (check-no-raw-at! rest*)
    (parse-rest rest* true)))

(defn- map->raw [m]
  (let [vendor (or (:subprotocol m) (:vendor m) (:dbtype m))
        _ (when (and (some? vendor) (not (vendor-ok? vendor)))
            (sql-error! "Unsupported database vendor, expected mysql or mariadb"
                        {:field :vendor}))
        sub (when-let [sn (:subname m)]
              (when-not (and (string? sn) (str/starts-with? sn "//"))
                (sql-error! "Invalid subname" {:field :subname}))
              (do (check-no-raw-at! (subs sn 2)) (parse-rest (subs sn 2) false)))
        explicit (cond-> (select-keys m [:host :port :user :password :read-only
                                         :ssl-ca :ssl-verify :connect-timeout
                                         :read-timeout :write-timeout])
                   (or (:dbname m) (:name m)) (assoc :dbname (or (:dbname m) (:name m))))]
    (merge sub (into {} (remove (comp nil? val)) explicit))))

(defn parse
  "Normalize a mysql:// or mariadb:// URI string, or a next.jdbc /
  clojure.jdbc map, into {:host :port :user :password :dbname :read-only
  :ssl-ca :ssl-verify :connect-timeout :read-timeout :write-timeout}."
  [spec]
  (let [raw (cond (string? spec) (uri->raw spec)
                  (map? spec) (map->raw spec)
                  :else (sql-error! "Connection spec must be a URI string or a map"
                                    {:field :spec}))
        _ (doseq [k [:user :password]]
            (when (and (some? (get raw k)) (not (string? (get raw k)))) (bad! k)))
        out (cond-> {:host (or (:host raw) "127.0.0.1")
                     :port (if (some? (:port raw)) (parse-port (:port raw) :port) 3306)
                     :read-only (if (some? (:read-only raw)) (parse-bool (:read-only raw) :read-only) false)
                     :ssl-verify (if (some? (:ssl-verify raw)) (parse-verify (:ssl-verify raw) :ssl-verify) :full)}
              (:user raw) (assoc :user (:user raw))
              (:password raw) (assoc :password (:password raw))
              (:dbname raw) (assoc :dbname (:dbname raw))
              (:ssl-ca raw) (assoc :ssl-ca (:ssl-ca raw)))
        out (reduce (fn [m k]
                      (if (some? (get raw k))
                        (assoc m k (parse-timeout (get raw k) k))
                        m))
                    out [:connect-timeout :read-timeout :write-timeout])]
    (when (and (= :ca-only (:ssl-verify out)) (not (:ssl-ca out)))
      (sql-error! "ssl-verify ca-only needs ssl-ca" {:field :ssl-ca}))
    out))

(defn describe
  "user@host:port/dbname, without the password. user@ and /dbname drop when nil."
  [{:keys [host port user dbname]}]
  (str (when user (str user "@"))
       (if (str/includes? host ":") (str "[" host "]") host) ":" port
       (when dbname (str "/" dbname))))
