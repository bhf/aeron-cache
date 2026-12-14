(ns aeroncache.jepsen.client
  "HTTP client that drives the single shared gateway (:7070) on behalf of the
  Jepsen worker threads. The gateway embeds an Aeron Cluster client that always
  talks to the current leader and fails over on leader change, so there is one
  logical client-of-the-cluster regardless of how many worker threads use it.

  Correctness note: an operation whose outcome is unknown (timeout, 5xx,
  connection refused during a partition) is reported as :info for writes (it may
  or may not have committed) and :fail for reads (a read that did not return a
  value changed nothing). Reporting an indeterminate write as :fail would be a
  lie to the linearizability checker."
  (:require [clojure.tools.logging :refer [info warn]]
            [clj-http.client :as http]
            [cheshire.core :as json]
            [jepsen [client :as client]
                    [independent :as independent]
                    [util :as util]]
            [slingshot.slingshot :refer [try+ throw+]]))

(def cache-id "jepsen")
(def timeout-ms 5000)

(defn base-url [test]
  (str "http://" (:gateway test) ":7070/api/v1/cache"))

(def http-opts
  {:socket-timeout     timeout-ms
   :connection-timeout timeout-ms
   :throw-exceptions   false
   :as                 :json
   ;; Parse the JSON body on error responses too (the gateway returns a JSON
   ;; operationStatus on 400/404/503); without this clj-http only coerces 2xx.
   :coerce             :always
   :accept             :json})

(defn create-cache!
  "Create the shared KV cache. Retried until the cluster has a leader and the
  gateway is connected (a forming cluster answers 503 'Cluster not connected').
  Because every worker calls this, the race is expected: the first create wins
  with 200 SUCCESS and the rest get 400 CACHE_EXISTS -- both mean the cache is
  ready, so both are accepted."
  [test]
  (util/await-fn
    (fn []
      (let [resp      (http/put (str (base-url test) "/" cache-id) http-opts)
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

(defn read-key
  "Returns the value (as a Long) for key k, or nil if absent."
  [test k]
  (let [resp (http/get (str (base-url test) "/" cache-id "/" k) http-opts)]
    (cond
      (= 200 (:status resp)) (some-> resp :body :value Long/parseLong)
      (= 404 (:status resp)) nil
      :else (throw+ {:type :read-failed :status (:status resp)}))))

(defn write-key!
  [test k v]
  (let [resp (http/post (str (base-url test) "/" cache-id)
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
    (create-cache! test))

  (invoke! [this test op]
    (let [[k v] (:value op)]
      (try+
        (case (:f op)
          :read  (assoc op :type :ok
                        :value (independent/tuple k (read-key test k)))
          :write (do (write-key! test k v)
                     (assoc op :type :ok)))
        (catch [:type :read-failed] e
          (assoc op :type :fail :error (:status e)))
        (catch [:type :write-failed] e
          (assoc op :type :info :error (:status e)))
        (catch java.net.ConnectException _
          (assoc op :type (if (= :read (:f op)) :fail :info) :error :conn-refused))
        (catch java.net.SocketTimeoutException _
          (assoc op :type (if (= :read (:f op)) :fail :info) :error :timeout))
        (catch java.io.IOException e
          (assoc op :type (if (= :read (:f op)) :fail :info)
                 :error (str "io:" (.getMessage ^java.io.IOException e)))))))

  (teardown! [this test])

  (close! [this test]))

(defn client [] (->Client nil))
