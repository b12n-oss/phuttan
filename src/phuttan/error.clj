(ns phuttan.error
  "The one way phuttan throws a SQL-level error.")

(defn sql-error!
  "Throw an ex-info marked :jdbc/sql-error. Callers never put a password, a
  URI or a full SQL string in msg or data."
  ([msg] (sql-error! msg {}))
  ([msg data] (throw (ex-info msg (assoc data :jdbc/sql-error true)))))
