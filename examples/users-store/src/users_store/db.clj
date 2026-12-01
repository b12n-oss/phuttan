(ns users-store.db
  "A users store written for next.jdbc and HoneySQL against MySQL. It started
  on the JVM with HikariCP and Connector/J, and runs on Jolt through phuttan
  with the changes the README lists."
  (:require [honey.sql :as sql]
            [next.jdbc :as jdbc]
            [next.jdbc.result-set :as rs]
            [phuttan.jdbc]))

(defn create-datasource
  "A next.jdbc datasource for a {:dbtype \"mysql\" ...} map. It opens a
  connection per call, since Jolt has no HikariCP. :maximum-pool-size is
  accepted and ignored, so the JVM config still loads."
  [db-spec]
  (jdbc/get-datasource (dissoc db-spec :maximum-pool-size)))

(defn find-user-by-id
  "Find user by ID"
  [datasource user-id]
  (let [query (sql/format {:select [:*]
                           :from [:users]
                           :where [:= :id user-id]})]
    (jdbc/execute-one! datasource query
                       {:builder-fn rs/as-unqualified-lower-maps})))

(defn find-user-by-email
  "Find user by email"
  [datasource email]
  (let [query (sql/format {:select [:*]
                           :from [:users]
                           :where [:= :email email]})]
    (jdbc/execute-one! datasource query
                       {:builder-fn rs/as-unqualified-lower-maps})))

(defn create-user!
  "Insert a new user and answer its :id, :email and :created_at. MySQL has no
  RETURNING, so the new id comes back as :GENERATED_KEY and the row is read
  in the same transaction."
  [datasource user-data]
  (jdbc/with-transaction [tx datasource]
    (let [query (sql/format {:insert-into :users
                             :values [user-data]})
          {id :GENERATED_KEY} (jdbc/execute-one! tx query {:return-keys true})]
      (select-keys (find-user-by-id tx id) [:id :email :created_at]))))

(defn update-user!
  "Update user by ID and answer the updated row, or nil when there's no such
  user. The row is read back in the same transaction, in place of RETURNING *,
  by the new :id when updates changes it. The update count isn't used to tell
  whether the user exists, because libmariadb counts only rows whose values
  changed."
  [datasource user-id updates]
  (jdbc/with-transaction [tx datasource]
    (jdbc/execute-one! tx (sql/format {:update :users
                                       :set updates
                                       :where [:= :id user-id]}))
    (find-user-by-id tx (get updates :id user-id))))

(defn delete-user!
  "Delete user by ID"
  [datasource user-id]
  (let [query (sql/format {:delete-from :users
                           :where [:= :id user-id]})]
    (jdbc/execute-one! datasource query)))

(defn list-users
  "List users with pagination"
  [datasource & {:keys [limit offset]
                 :or {limit 20
                      offset 0}}]
  (let [query (sql/format {:select [:*]
                           :from [:users]
                           :order-by [[:created-at :desc]]
                           :limit limit
                           :offset offset})]
    (jdbc/execute! datasource query
                   {:builder-fn rs/as-unqualified-lower-maps})))
