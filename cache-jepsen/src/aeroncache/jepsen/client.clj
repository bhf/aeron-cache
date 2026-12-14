(ns aeroncache.jepsen.client
  "HTTP clients that drive the single shared gateway (:7070) on behalf of the
  Jepsen worker threads. The gateway embeds an Aeron Cluster client that always
  talks to the current leader and fails over on leader change, so there is one
  logical client-of-the-cluster regardless of how many worker threads use it.

  Three clients, one per workload:
    - `client`         single-item KV register (Elle, single-mop txns)
    - `counter-client` a single distributed counter (jepsen.checker/counter)
    - `bulk-client`    multi-key transactions over the atomic bulk-ops endpoint
                       (Elle, multi-mop txns)

  Correctness note: an operation whose outcome is unknown (timeout, 5xx,
  connection refused during a partition) is reported as :info for writes (it may
  or may not have committed) and :fail for reads (a read that did not return a
  value changed nothing). Reporting an indeterminate write as :fail would be a
  lie to the consistency checker."
  (:require [clojure.tools.logging :refer [info warn]]
            [clj-http.client :as http]
            [cheshire.core :as json]
            [jepsen [client :as client]
                    [util :as util]]
            [slingshot.slingshot :refer [try+ throw+]]))

;; Distinct cache ids so the three workloads never share state if run back to back
;; against a reused cluster.
(def kv-cache-id "jepsen")
(def counter-cache-id "jepsen-counter")
(def bulk-cache-id "jepsen-bulk")

;; Single global counter key for the counter workload.
(def counter-key "count")

;; Generous enough to absorb a leader election / gateway reconnect without
;; declaring a false timeout, but bounded so a truly stuck op doesn't stall a
;; worker for long.
(def timeout-ms 10000)

(defn- root [test] (str "http://" (:gateway test) ":7070"))
(defn kv-url      [test] (str (root test) "/api/v1/cache"))
(defn counter-url [test] (str (root test) "/api/v1/counters"))
(defn bulk-url    [test] (str (root test) "/api/v1/cache/bulkops/"))

(def http-opts
  {:socket-timeout     timeout-ms
   :connection-timeout timeout-ms
   :throw-exceptions   false
   :as                 :json
   ;; Parse the JSON body on error responses too (the gateway returns a JSON
   ;; operationStatus on 400/404/503); without this clj-http only coerces 2xx.
   :coerce             :always
   :accept             :json})

(defn- err->str
  "Render whatever try+ caught (a Throwable, a slingshot map, or other) as a
  short error string for the op's :error field."
  [e]
  (cond
    (instance? Throwable e)
    (str (.getSimpleName (class e)) ": " (.getMessage ^Throwable e))
    (map? e)
    (str (:type e) " status=" (:status e) " op=" (:op-status e))
    :else (str e)))

(defn create-cache!
  "PUT the given create-url to create a cache. Retried until the cluster has a
  leader and the gateway is connected (a forming cluster answers 503 'Cluster
  not connected'). Because every worker calls this, the create race is expected:
  the first create wins with 2xx SUCCESS and the rest get 400 CACHE_EXISTS --
  both mean the cache is ready, so both are accepted."
  [create-url]
  (util/await-fn
    (fn []
      (let [resp      (http/put create-url http-opts)
            op-status (-> resp :body :operationStatus)]
        (when-not (or (<= 200 (:status resp) 299)
                      (= "CACHE_EXISTS" op-status))
          (throw+ {:type      :create-cache-failed
                   :status    (:status resp)
                   :op-status op-status}))
        resp))
    {:retry-interval 1000
     :timeout        120000
     :log-message    "Waiting for cluster/gateway to accept cache creation"}))

;; ---------------------------------------------------------------------------
;; KV register workload
;; ---------------------------------------------------------------------------

(defn read-key
  "Returns the value (as a Long) for key k, or nil if absent."
  [test k]
  (let [resp (http/get (str (kv-url test) "/" kv-cache-id "/" k) http-opts)]
    (cond
      (= 200 (:status resp)) (some-> resp :body :value Long/parseLong)
      (= 404 (:status resp)) nil
      :else (throw+ {:type :read-failed :status (:status resp)}))))

(defn write-key!
  [test k v]
  (let [resp (http/post (str (kv-url test) "/" kv-cache-id)
                        (assoc http-opts
                               :content-type :json
                               :body (json/generate-string {:key   (str k)
                                                            :value (str v)})))]
    (when-not (<= 200 (:status resp) 299)
      (throw+ {:type :write-failed :status (:status resp)}))))

(defrecord Client [node]
  client/Client
  (open! [this test node]
    (assoc this :node node))

  (setup! [this test]
    ;; create-cache! is safe to call from every worker; the first wins and the
    ;; rest see an already-created cache (2xx) or retry briefly.
    (create-cache! (str (kv-url test) "/" kv-cache-id)))

  (invoke! [this test op]
    ;; op :value is an Elle transaction: a vector of [:r k nil] / [:w k v] mops.
    ;; We execute each mop against the single-item API (reads filled in with the
    ;; observed value) and return the completed txn.
    (try+
      (assoc op :type :ok
             :value (mapv (fn [[f k v]]
                            (case f
                              :r [:r k (read-key test k)]
                              :w (do (write-key! test k v) [:w k v])))
                          (:value op)))
      (catch Object e
        ;; A failed read changes nothing (:fail); a write whose outcome is
        ;; unknown may or may not have committed (:info). With single-mop txns
        ;; this is exact; if any write is present we conservatively say :info.
        (let [writes? (some (fn [[f]] (= :w f)) (:value op))]
          (assoc op
                 :type  (if writes? :info :fail)
                 :error (err->str e))))))

  (teardown! [this test])

  (close! [this test]))

(defn client [] (->Client nil))

;; ---------------------------------------------------------------------------
;; Counter workload
;; ---------------------------------------------------------------------------

(defn seed-counter!
  "Create the counter key with value 0. Increment/decrement/set all require the
  key to already exist (they return UNKNOWN_KEY otherwise), so the key must be
  seeded before any add. Safe to call from every worker: Jepsen completes all
  client setup! before the generator starts, so every seed lands before any
  increment -- no worker's seed can reset a counter mid-run."
  [test]
  (util/await-fn
    (fn []
      (let [resp (http/post (str (counter-url test) "/" counter-cache-id)
                            (assoc http-opts
                                   :content-type :json
                                   :body (json/generate-string {:key   counter-key
                                                                :value 0})))]
        (when-not (= 200 (:status resp))
          (throw+ {:type      :counter-seed-failed
                   :status    (:status resp)
                   :op-status (-> resp :body :operationStatus)}))
        resp))
    {:retry-interval 1000
     :timeout        60000
     :log-message    "Seeding counter key"}))

(defn add-counter!
  "Apply a signed delta to the counter: positive via increment, negative via
  decrement. Returns the counter value after the operation."
  [test delta]
  (let [increment? (>= delta 0)
        op-url     (str (counter-url test) "/"
                        (if increment? "increment" "decrement") "/"
                        counter-cache-id)
        resp       (http/post op-url
                              (assoc http-opts
                                     :content-type :json
                                     :body (json/generate-string
                                             {:key    counter-key
                                              :amount (abs delta)})))]
    (when-not (= 200 (:status resp))
      (throw+ {:type :counter-add-failed :status (:status resp)}))
    (-> resp :body :value long)))

(defn read-counter
  "Returns the current counter value as a Long."
  [test]
  (let [resp (http/get (str (counter-url test) "/" counter-cache-id "/" counter-key)
                       http-opts)]
    (if (= 200 (:status resp))
      (-> resp :body :value long)
      (throw+ {:type :counter-read-failed :status (:status resp)}))))

(defrecord CounterClient [node]
  client/Client
  (open! [this test node]
    (assoc this :node node))

  (setup! [this test]
    (create-cache! (str (counter-url test) "/" counter-cache-id))
    (seed-counter! test))

  (invoke! [this test op]
    (case (:f op)
      :add  (try+
              (add-counter! test (:value op))
              (assoc op :type :ok)
              (catch Object e
                ;; An add whose outcome is unknown may or may not have applied;
                ;; the counter checker treats :info adds as possibly-applied.
                (assoc op :type :info :error (err->str e))))
      :read (try+
              (assoc op :type :ok :value (read-counter test))
              (catch Object e
                (assoc op :type :fail :error (err->str e))))))

  (teardown! [this test])

  (close! [this test]))

(defn counter-client [] (->CounterClient nil))

;; ---------------------------------------------------------------------------
;; Bulk-atomic (multi-key transactional) workload
;; ---------------------------------------------------------------------------

(defn- mop->bulk-op
  "Translate one Elle mop ([:r k nil] / [:w k v]) into a bulk CacheOperationRequest
  map. The cluster applies the operations in list order within a single RAFT
  commit, so an intra-transaction read sees prior writes in the same txn."
  [[f k v]]
  {:operationType (case f :r "GET_ITEM" :w "ADD_ITEM")
   :ttl           0
   :counterValue  0
   :requestId     (str (java.util.UUID/randomUUID))
   :cacheId       bulk-cache-id
   :key           (str k)
   :value         (if (= f :w) (str v) "")})

(defn- bulk-read-value
  "The Long value from a GET_ITEM operation response, or nil if the key was
  absent (UNKNOWN_KEY)."
  [opr]
  (let [v (:value opr)]
    (when (and (= "SUCCESS" (:status opr)) v (not= "" v))
      (Long/parseLong v))))

(defn bulk-txn!
  "Send one Elle transaction (a vector of mops) as a single atomic bulk request.
  Returns the ordered vector of per-operation response maps."
  [test mops]
  (let [body {:requestId  (str (java.util.UUID/randomUUID))
              :operations (mapv mop->bulk-op mops)}
        resp (http/post (bulk-url test)
                        (assoc http-opts
                               :content-type :json
                               :body (json/generate-string body)))]
    (when-not (<= 200 (:status resp) 299)
      (throw+ {:type :bulk-failed :status (:status resp)}))
    (-> resp :body :operationResponses)))

(defrecord BulkClient [node]
  client/Client
  (open! [this test node]
    (assoc this :node node))

  (setup! [this test]
    (create-cache! (str (kv-url test) "/" bulk-cache-id)))

  (invoke! [this test op]
    ;; op :value is an Elle transaction. The whole transaction is one atomic
    ;; bulk request; we fill reads from the positionally-matching responses.
    (try+
      (let [mops      (:value op)
            responses (bulk-txn! test mops)
            completed (mapv (fn [[f k v] opr]
                              (case f
                                :r [:r k (bulk-read-value opr)]
                                :w [:w k v]))
                            mops responses)]
        (assoc op :type :ok :value completed))
      (catch Object e
        (let [writes? (some (fn [[f]] (= :w f)) (:value op))]
          (assoc op
                 :type  (if writes? :info :fail)
                 :error (err->str e))))))

  (teardown! [this test])

  (close! [this test]))

(defn bulk-client [] (->BulkClient nil))
