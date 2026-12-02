(ns phuttan.mysql
  "The core of the driver: connect, close, execute and batch over libmariadb's
  text protocol. A handle is a tagged table holding the MYSQL pointer and the
  session facts the callers need. Nothing here prints a password, a URI or a
  spec map."
  (:require [clojure.string :as str]
            [jolt.ffi :as ffi]
            [phuttan.error :as error]
            [phuttan.ffi :as f]
            [phuttan.read-only :as read-only]
            [phuttan.spec :as spec]
            [phuttan.sql :as sql]
            [phuttan.types :as types]))

(def ^:private handle-tag :phuttan/handle)

(clojure.core/__register-class-methods! handle-tag
                                        {"toString" (fn [self] (str "phuttan.mysql[" (jolt.host/ref-get self :desc) "]"))})

(defn- get* [h k] (jolt.host/ref-get h k))
(defn- put! [h k v] (jolt.host/ref-put! h k v))

(defn- mysql-ptr
  "The MYSQL pointer of an open handle."
  [h]
  (when (get* h :closed)
    (error/sql-error! "The MySQL connection is closed" {:host (get* h :host)}))
  (get* h :mysql))

(defn- error-data
  "The ex-data for the error m is holding. :jdbc/error-code and :jdbc/sql-state
  are what jolt-lang/db's shim hands to SQLException's getErrorCode and
  getSQLState."
  [m host]
  (let [errno (f/mysql_errno m) state (f/mysql_sqlstate m)]
    {:errno errno :sqlstate state :host host
     :jdbc/error-code errno :jdbc/sql-state state}))

(defn- mysql-failure!
  "Throws the error m is holding: errno, SQLSTATE and message, naming host."
  [m host prefix]
  (error/sql-error! (str prefix (f/mysql_error m)) (error-data m host)))

(defn- server-error! [m host]
  (error/sql-error! (str "MySQL error " (f/mysql_errno m) " (" (f/mysql_sqlstate m) ") on " host
                         ": " (f/mysql_error m))
                    (error-data m host)))

(defn- read-cells [res fields]
  (let [n (count fields)
        ps (ffi/sizeof :pointer)]
    (loop [acc []]
      (let [row (f/mysql_fetch_row res)]
        (if (ffi/null? row)
          acc
          (let [lens (f/mysql_fetch_lengths res)]
            (when (ffi/null? lens)
              (error/sql-error! "mysql_fetch_lengths returned NULL" {}))
            (recur (conj acc
                         (mapv (fn [i]
                                 (let [cell (ffi/read row :pointer (* i ps))]
                                   (types/decode (nth fields i)
                                                 (when-not (ffi/null? cell)
                                                   (ffi/read-array cell (ffi/read lens :ulong (* i (ffi/sizeof :ulong))))))))
                               (range n))))))))))

(defn- drain-results!
  "A CALL can answer several result sets. The first is the caller's, and the
  rest are read and thrown away, because an unread one leaves the next
  statement failing with error 2014. A failure in a later result is thrown."
  [m host]
  (while (not (zero? (f/mysql_more_results m)))
    (when-not (zero? (f/mysql_next_result m))
      (server-error! m host))
    (let [res (f/mysql_store_result m)]
      (when-not (ffi/null? res) (f/mysql_free_result res)))))

(defn- run!*
  "Sends the finished SQL string and reads the outcome."
  [h ^String sql-text]
  (let [m (mysql-ptr h)
        host (get* h :host)
        bs (.getBytes sql-text "UTF-8")
        rc (f/with-c-strings [bs] (fn [p] (f/mysql_real_query m p (alength bs))))]
    (when-not (zero? rc) (server-error! m host))
    (let [res (f/mysql_store_result m)
          out (if (ffi/null? res)
                (if (zero? (f/mysql_field_count m))
                  (let [n (f/mysql_affected_rows m)]
                    ;; (my_ulonglong)-1 means the statement was an error or a SELECT
                    (when (= n 18446744073709551615N) (server-error! m host))
                    {:labels [] :rows [] :count n :insert-id (f/mysql_insert_id m)})
                  (server-error! m host))
                (try
                  (let [fields (mapv (fn [i] (f/read-field res i)) (range (f/mysql_num_fields res)))]
                    {:labels (mapv :name fields)
                     :rows (read-cells res fields)
                     :count 0
                     :insert-id 0})
                  (finally (f/mysql_free_result res))))]
      (drain-results! m host)
      out)))

(defn- escaper [h]
  (let [m (mysql-ptr h)]
    (fn [^String s]
      (let [bs (.getBytes s "UTF-8")
            len (alength bs)
            out (ffi/alloc (inc (* 2 len)))]
        (try
          (let [n (f/with-c-strings [bs]
                    (fn [from] (f/mysql_real_escape_string m out from len)))]
            (when (or (neg? n) (= n 18446744073709551615N))
              (error/sql-error! "mysql_real_escape_string failed" {}))
            (String. (ffi/read-array out n) "UTF-8"))
          (finally (ffi/free out)))))))

(def ^:private no-backslash-escapes 512)

(defn- backslash-escapes?
  "False while the session has NO_BACKSLASH_ESCAPES. libmariadb refreshes
  server_status after every statement, and mysql_real_escape_string reads the
  same flag."
  [m]
  (zero? (bit-and (f/server-status m) no-backslash-escapes)))

(defn execute-any
  "Runs sql with params inlined. Answers {:labels :rows :count :insert-id}."
  [h sql-text params]
  (let [m (mysql-ptr h)
        backslash? (backslash-escapes? m)
        text (sql/inline sql-text params {:escape (escaper h)
                                          :backslash-escapes? backslash?})]
    (when (get* h :client-check)
      (read-only/check! text backslash?))
    (put! h :fresh-begin false)
    (let [out (run!* h text)]
      ;; the shim opens a transaction with exactly "BEGIN"; set-isolation! may
      ;; restart it only while nothing else has run in it
      (when (= "BEGIN" text) (put! h :fresh-begin true))
      out)))

(defn- run-internal!
  "Runs a statement of the driver's own, skipping the client read-only check.
  It leaves :fresh-begin alone, so it must never run the caller's SQL: only
  execute-any runs that, and it clears the flag first."
  [h sql-text]
  (run!* h sql-text))

(defn read-only?
  "True when the connection was opened with :read-only true."
  [h]
  (boolean (get* h :read-only)))

(defn set-read-only!
  "On a connection opened read-only, true does nothing and false throws. On a
  writable one it turns the client check on or off; the server session is
  untouched."
  [h on?]
  (if (get* h :read-only)
    (when-not on?
      (error/sql-error! "this connection was opened with :read-only true and stays read-only"
                        {:host (get* h :host)}))
    (put! h :client-check (boolean on?)))
  nil)

(def ^:private isolation-names
  {1 "READ UNCOMMITTED" 2 "READ COMMITTED" 4 "REPEATABLE READ" 8 "SERIALIZABLE"})

(defn set-isolation!
  "Sends a JDBC isolation level (1, 2, 4 or 8) to the server as the session
  level. MySQL fixes a transaction's level when it begins, and the shim sends
  BEGIN before clojure.jdbc sets the level, so while nothing else has run in
  that transaction it is committed empty and begun again at the new level.
  Once a statement has run, the work is left alone and the level starts with
  the next transaction, as with Connector/J. It runs as the driver's own
  statement, so a read-only connection accepts it, and it doesn't change the
  session's access mode."
  [h level in-tx?]
  (let [l (or (isolation-names level)
              (error/sql-error! (str "Unsupported transaction isolation level: " level)
                                {:level level}))
        set-session (str "SET SESSION TRANSACTION ISOLATION LEVEL " l)]
    (if (and in-tx? (get* h :fresh-begin))
      (do (run-internal! h "COMMIT")
          ;; BEGIN runs even when SET fails, so the server matches the shim,
          ;; which still thinks a transaction is open. SET's error is the one
          ;; thrown when both fail.
          (let [set-error (try (run-internal! h set-session) nil
                               (catch Throwable e e))]
            (try (run-internal! h "BEGIN")
                 (catch Throwable e
                   (throw (or set-error e))))
            (when set-error (throw set-error))))
      (run-internal! h set-session))
    nil))

(defn get-isolation
  "The session's isolation level as a JDBC int, read from the server.
  MariaDB before 11.1 has only the older @@tx_isolation, so an unknown
  variable error (1193) falls back to that."
  [h]
  (let [v (ffirst (:rows (try (run-internal! h "SELECT @@transaction_isolation")
                              (catch Throwable e
                                (if (= 1193 (:errno (ex-data e)))
                                  (run-internal! h "SELECT @@tx_isolation")
                                  (throw e))))))]
    (or ({"READ-UNCOMMITTED" 1 "READ-COMMITTED" 2 "REPEATABLE-READ" 4 "SERIALIZABLE" 8} v)
        (error/sql-error! (str "unknown transaction isolation level from the server: " v)
                          {:host (get* h :host)}))))

(defn query-raw [h sql-text params]
  (select-keys (execute-any h sql-text params) [:labels :rows]))

(defn update! [h sql-text params]
  (:count (execute-any h sql-text params)))

(defn execute-batch
  "Runs sql once per group of params, in one transaction unless the session is
  already inside one. Answers one result map per group."
  [h sql-text groups]
  (let [m (mysql-ptr h)
        own? (zero? (bit-and (f/server-status m) 1))]
    (when own? (run!* h "BEGIN"))
    (try
      (let [rs (mapv (fn [g] (execute-any h sql-text g)) groups)]
        (when own? (run!* h "COMMIT"))
        rs)
      (catch Throwable e
        (when own?
          (try (run!* h "ROLLBACK") (catch Throwable _ nil)))
        (throw e)))))

(defn max-params [_h] 65535)

(defn close
  "Closes the connection. Calling it again does nothing."
  [h]
  (when-not (get* h :closed)
    (put! h :closed true)
    (f/mysql_close (get* h :mysql)))
  nil)

(def ^:private mysql-opt-reconnect 20)
(def ^:private opt-connect-timeout 0)
(def ^:private opt-read-timeout 11)
(def ^:private opt-write-timeout 12)
(def ^:private opt-ssl-verify-server-cert 21)
(def ^:private opt-plugin-dir 22)
(def ^:private opt-ssl-ca 27)
(def ^:private opt-ssl-enforce 38)
(def ^:private opt-tls-verification-callback 7031)
(def ^:private tls-verify-host 2)

;; Made once per process and kept here so it is never collected. It runs inside
;; the :blocking mysql_real_connect, so it is :collect-safe. libmariadb's own
;; check is called with the HOST bit cleared: the chain and the validity period
;; still count, only the hostname match is dropped. Nothing may throw out of a
;; C callback, so any throwable answers 1 (failure).
(defonce ^:private verify-callback
  (ffi/foreign-callable
   (fn [ctls flags]
     (try
       (f/ma_pvio_tls_verify_server_cert ctls (bit-and flags (bit-not tls-verify-host)))
       (catch Throwable _ 1)))
   [:pointer :uint] :int :collect-safe))

(def ^:private client-found-rows 2)

(defn- plugin-dir [] (let [d (System/getenv "PHUTTAN_PLUGIN_DIR")] (when-not (str/blank? d) d)))

(defn- option!
  "Throws when rc, the answer of a mysql_options call, is nonzero. Names the
  option, never its value. The caller (connect) closes the handle on a throw."
  [what rc host]
  (when-not (zero? rc)
    (error/sql-error! (str "could not set MySQL option " what) {:host host}))
  nil)

(defn- require-verified-tls! [m host]
  (option! "ssl-enforce" (f/set-int-option! m opt-ssl-enforce 1) host)
  (option! "ssl-verify-server-cert" (f/set-int-option! m opt-ssl-verify-server-cert 1) host))

(defn- connect-session! [m s host desc]
  ;; A silent reconnect would start a fresh session and drop its READ ONLY.
  (option! "reconnect" (f/set-int-option! m mysql-opt-reconnect 0) host)
  (when-let [dir (plugin-dir)]
    (option! "plugin-dir" (f/set-string-option! m opt-plugin-dir dir) host))
  (option! "connect-timeout" (f/set-int-option! m opt-connect-timeout (or (:connect-timeout s) 10)) host)
  (when (:read-timeout s)
    (option! "read-timeout" (f/set-int-option! m opt-read-timeout (:read-timeout s)) host))
  (when (:write-timeout s)
    (option! "write-timeout" (f/set-int-option! m opt-write-timeout (:write-timeout s)) host))
  (when (:ssl-ca s)
    (option! "ssl-ca" (f/set-string-option! m opt-ssl-ca (:ssl-ca s)) host))
  ;; :full and :ca-only set TLS and the certificate check explicitly, because
  ;; a libmariadb build chooses its own defaults: Ubuntu 26.04's leaves both
  ;; off, so a connection could otherwise go out in plain text.
  (case (:ssl-verify s)
    :full (require-verified-tls! m host)
    :ca-only (do (when-not (f/tls-verify-exported?)
                   (error/sql-error! (str "ssl-verify ca-only isn't available with this libmariadb build,"
                                          " which doesn't export ma_pvio_tls_verify_server_cert")
                                     {:host host}))
                 (require-verified-tls! m host)
                 (option! "tls-verification-callback"
                          (f/mysql_optionsv_ptr m opt-tls-verification-callback verify-callback) host))
    :none (option! "ssl-verify-server-cert" (f/set-int-option! m opt-ssl-verify-server-cert 0) host))
  ;; CLIENT_FOUND_ROWS makes an UPDATE count the rows it matched, not only the
  ;; ones it changed, which is what Connector/J reports by default
  (let [r (f/with-c-strings [(:host s) (:user s) (:password s) (:dbname s)]
            (fn [hp up pp dp] (f/mysql_real_connect m hp up pp dp (:port s) ffi/null client-found-rows)))]
    (when (ffi/null? r)
      (let [msg (f/mysql_error m)
            hint (when (str/includes? msg "could not be loaded")
                   (str " (plugin dir: " (or (plugin-dir) "libmariadb's default")
                        "; set PHUTTAN_PLUGIN_DIR to override)"))]
        (error/sql-error! (str "MySQL connect to " desc " failed: " msg hint)
                          (error-data m host))))
    (when-not (zero? (f/with-c-strings ["utf8mb4"] (fn [cs] (f/mysql_set_character_set m cs))))
      (mysql-failure! m host (str "MySQL connect to " desc " failed: ")))))

(defn- verify-read-only!
  "Checks the read-back of @@session.transaction_read_only. Unless it is the
  number 1, closes h and throws."
  [h v]
  (when-not (and (number? v) (== 1 v))
    (close h)
    (error/sql-error! (str "MySQL on " (get* h :host) " did not accept a read-only session")
                      {:host (get* h :host)}))
  nil)

(defn- verify-sql-mode!
  "Under ANSI_QUOTES a \"...\" string is an identifier, so a backslash inside it
  is no escape and the client check misreads where a string ends. A read-only
  connection therefore refuses a session with that mode: closes h and throws."
  [h mode]
  (when (str/includes? (str/upper-case (str mode)) "ANSI_QUOTES")
    (close h)
    (error/sql-error! "read-only connections need a sql_mode without ANSI_QUOTES"
                      {:host (get* h :host)}))
  nil)

(defn connect
  "Opens a connection from a URI string or a spec map. Answers a handle."
  [uri-or-spec]
  (f/ensure-loaded!)
  (let [s (spec/parse uri-or-spec)
        desc (spec/describe s)
        host (str (:host s) ":" (:port s))
        m (f/mysql_init ffi/null)]
    (when (ffi/null? m)
      (error/sql-error! (str "MySQL connect to " desc " failed: mysql_init returned NULL")
                        {:host host}))
    (try
      (connect-session! m s host desc)
      (catch Throwable e
        (try (f/mysql_close m) (catch Throwable _ nil))
        (throw e)))
    (let [h (jolt.host/tagged-table handle-tag)]
      (put! h :mysql m)
      (put! h :desc desc)
      (put! h :host host)
      (put! h :read-only false)
      (put! h :client-check false)
      (put! h :closed false)
      (when (:read-only s)
        (try
          (run-internal! h "SET SESSION TRANSACTION READ ONLY")
          (verify-read-only!
           h (first (first (:rows (run-internal! h "SELECT @@session.transaction_read_only")))))
          (verify-sql-mode!
           h (first (first (:rows (run-internal! h "SELECT @@session.sql_mode")))))
          (catch Throwable e
            (close h)
            (throw e)))
        (put! h :read-only true)
        (put! h :client-check true))
      h)))
