(ns phuttan.ffi
  "The libmariadb binding: one ffi/defcfn per C function, the library loader
  and the few helpers every caller needs. Requiring this namespace doesn't load
  the library; ensure-loaded! does, and the bindings resolve at their first
  call, the way jolt-lang/db's pg.clj does it."
  (:require [clojure.string :as str]
            [jolt.ffi :as ffi]
            [phuttan.error :as error]))

(def ^:private mac-paths
  ["/opt/homebrew/opt/mariadb-connector-c/lib/libmariadb.dylib"
   "/usr/local/opt/mariadb-connector-c/lib/libmariadb.dylib"
   "libmariadb.3.dylib"
   "libmariadb.dylib"])

(def ^:private other-paths ["libmariadb.so.3" "libmariadb.so"])

(defonce ^:private loaded-path (atom nil))
(defonce ^:private load-lock (Object.))

(defn- try-load
  "Loads path. Answers {:path p} on success or {:cause msg} on failure, where
  msg is the loader's own message (a path, never a secret)."
  [path]
  (try (ffi/load-library path) {:path path}
       (catch Throwable e {:cause (str (ex-message e))})))

(defn- load-first! []
  (let [env (System/getenv "PHUTTAN_LIBMARIADB")]
    (if (and env (not (str/blank? env)))
      (let [r (try-load env)]
        (or (:path r)
            (throw (ex-info (str "libmariadb did not load from PHUTTAN_LIBMARIADB=" env
                                 ": " (:cause r))
                            {}))))
      (let [candidates (if (str/starts-with? (str (System/getProperty "os.name")) "Mac")
                         mac-paths
                         other-paths)
            tried (map (fn [p] [p (try-load p)]) candidates)]
        (or (some (fn [[_ r]] (:path r)) tried)
            (throw (ex-info (str "libmariadb not found (tried: " (str/join ", " candidates)
                                 "; " (str/join "; " (map (fn [[_ r]] (:cause r)) tried))
                                 "). Install mariadb-connector-c or set PHUTTAN_LIBMARIADB to its path.")
                            {})))))))

(defn ensure-loaded!
  "Loads libmariadb once per process and returns the path that loaded.
  PHUTTAN_LIBMARIADB wins, and when it is set and fails there is no fallback.
  Threads that race here see the same path."
  []
  (or @loaded-path
      (locking load-lock
        (or @loaded-path
            (reset! loaded-path (load-first!))))))

(ffi/defcfn mysql_init "mysql_init" [:pointer] :pointer)
;; Connector/C's package version as a number: 30411 for 3.4.11.
(ffi/defcfn mysql_get_client_version "mysql_get_client_version" [] :ulong)
(ffi/defcfn mysql_options "mysql_options" [:pointer :int :pointer] :int)
;; mysql_optionsv is variadic, so it needs the declared tail: a fixed-arity
;; binding crashes on macOS arm64.
(ffi/defcfn mysql_optionsv_ptr "mysql_optionsv" [:pointer :int :& :pointer] :int)
(ffi/defcfn ma_pvio_tls_verify_server_cert "ma_pvio_tls_verify_server_cert" [:pointer :uint] :int)

(defn tls-verify-exported?
  "Does the loaded libmariadb export ma_pvio_tls_verify_server_cert? Ubuntu
  26.04's build doesn't, and :ca-only's callback needs it."
  []
  (some? (ffi/find-symbol "ma_pvio_tls_verify_server_cert")))
(ffi/defcfn mariadb_get_info "mariadb_get_info" [:pointer :int :pointer] :int)
(ffi/defcfn mysql_real_connect "mysql_real_connect"
  [:pointer :pointer :pointer :pointer :pointer :uint :pointer :ulong] :pointer :blocking)
(ffi/defcfn mysql_set_character_set "mysql_set_character_set" [:pointer :pointer] :int :blocking)
(ffi/defcfn mysql_real_query "mysql_real_query" [:pointer :pointer :ulong] :int :blocking)
(ffi/defcfn mysql_store_result "mysql_store_result" [:pointer] :pointer :blocking)
;; my_bool is a C char; :uint8 reads it as a number, where :char answers a Character.
(ffi/defcfn mysql_more_results "mysql_more_results" [:pointer] :uint8)
(ffi/defcfn mysql_next_result "mysql_next_result" [:pointer] :int :blocking)
(ffi/defcfn mysql_field_count "mysql_field_count" [:pointer] :uint)
(ffi/defcfn mysql_num_fields "mysql_num_fields" [:pointer] :uint)
(ffi/defcfn mysql_fetch_field_direct "mysql_fetch_field_direct" [:pointer :uint] :pointer)
(ffi/defcfn mysql_fetch_row "mysql_fetch_row" [:pointer] :pointer)
(ffi/defcfn mysql_fetch_lengths "mysql_fetch_lengths" [:pointer] :pointer)
(ffi/defcfn mysql_free_result "mysql_free_result" [:pointer] :void)
(ffi/defcfn mysql_affected_rows "mysql_affected_rows" [:pointer] :uint64)
(ffi/defcfn mysql_insert_id "mysql_insert_id" [:pointer] :uint64)
(ffi/defcfn mysql_errno "mysql_errno" [:pointer] :uint)
(ffi/defcfn mysql_error "mysql_error" [:pointer] :string)
(ffi/defcfn mysql_sqlstate "mysql_sqlstate" [:pointer] :string)
(ffi/defcfn mysql_close "mysql_close" [:pointer] :void :blocking)
(ffi/defcfn mysql_real_escape_string "mysql_real_escape_string" [:pointer :pointer :pointer :ulong] :ulong)
(ffi/defcfn mysql_get_server_info "mysql_get_server_info" [:pointer] :string)

(defn with-c-strings
  "Calls (apply f ptrs) with a UTF-8 C string pointer for each of strs (nil
  becomes ffi/null) and frees them afterwards, even when f or an allocation
  throws."
  [strs f]
  (let [made (atom [])]
    (try
      (doseq [s strs]
        (swap! made conj (if (nil? s) ffi/null (ffi/string->ptr s))))
      (apply f @made)
      (finally (doseq [p @made] (when-not (ffi/null? p) (ffi/free p)))))))

(defn set-string-option! [mysql opt s]
  (with-c-strings [s] (fn [p] (mysql_options mysql opt p))))

(defn set-int-option!
  "Sets an integer or my_bool option. libmariadb reads my_bool options from the
  first byte, which is right on little-endian hosts."
  [mysql opt n]
  (let [p (ffi/alloc 4)]
    (try (ffi/write p :uint n)
         (mysql_options mysql opt p)
         (finally (ffi/free p)))))

;; MYSQL_FIELD offsets, measured against libmariadb 3.4 headers: the same on
;; macOS arm64, Linux amd64 and Linux arm64.
(def ^:private off-name 0)
(def ^:private off-length 56)
(def ^:private off-flags 100)
(def ^:private off-charsetnr 108)
(def ^:private off-type 112)

(defn read-field [res i]
  (let [f (mysql_fetch_field_direct res i)]
    {:name (ffi/ptr->string (ffi/read f :pointer off-name))
     :length (ffi/read f :ulong off-length)
     :flags (ffi/read f :uint off-flags)
     :charsetnr (ffi/read f :uint off-charsetnr)
     :type (ffi/read f :int off-type)}))

(def ^:private connection-server-status 30)

(defn server-status
  "The connection's SERVER_STATUS bits (MARIADB_CONNECTION_SERVER_STATUS)."
  [mysql]
  (let [p (ffi/alloc 4)]
    (try (ffi/write p :uint 0)
         (when-not (zero? (mariadb_get_info mysql connection-server-status p))
           (error/sql-error! "mariadb_get_info(SERVER_STATUS) failed"))
         (ffi/read p :uint 0)
         (finally (ffi/free p)))))
