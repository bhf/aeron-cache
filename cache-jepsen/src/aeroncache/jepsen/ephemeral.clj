(ns aeroncache.jepsen.ephemeral
  "Lifecycle of the ephemeral (unclustered) Aeron Cache backend on a single
  Jepsen DB node.

  This is the same `cache-cluster-*-all.jar` the RAFT db uses, launched with
  `CACHE_MODE=SINGLE` so `CacheNodeApplication` dispatches to
  `EphemeralCacheApplication` instead of standing up a RAFT cluster. There is no
  consensus, no replication and no persistence: the point of running it under
  Jepsen is NOT fault tolerance (a single-process, non-persistent store has none
  to check) but the consistency checker. Concurrent clients drive the HTTP
  gateway, and Elle / the counter checker verify that the single egress agent
  that applies every operation keeps the history strict-serializable (register,
  bulk) or monotonic (counter) under load. This backend is therefore driven
  fault-free -- core.clj rejects a non-empty fault set for it.

  The node advertises its response-control endpoint under its own hostname, so
  the gateway (configured with EPHEMERAL_* pointing at this node) can reach it.
  The Jepsen node name must equal the container hostname, exactly as for the RAFT
  db."
  (:require [clojure.tools.logging :refer [info]]
            [jepsen [control :as c]
                    [db :as db]]
            [jepsen.control.util :as cu]
            [aeroncache.jepsen.db :as cluster-db]))

(def request-port 8075)
(def response-control-port 8076)

(defn start!
  [_test node]
  (let [jar (cluster-db/jar-path)]
    (info node "starting ephemeral (SINGLE-mode) cache")
    (c/su
      (cu/start-daemon!
        {:chdir cluster-db/dir :logfile cluster-db/log-file :pidfile cluster-db/pidfile}
        "/bin/bash" "-c"
        (str "export CACHE_MODE=SINGLE"
             " EPHEMERAL_REQUEST_ENDPOINT=0.0.0.0:" request-port
             " EPHEMERAL_RESPONSE_CONTROL_ENDPOINT=" node ":" response-control-port
             " CACHE_DATA_DIR=" cluster-db/data-dir
             " " cluster-db/aeron-low-cpu-env
             "; exec " cluster-db/java-bin
             " --enable-preview"
             " --add-opens=java.base/jdk.internal.misc=ALL-UNNAMED"
             " -jar " jar)))))

(defn stop!
  [_test node]
  (info node "stopping ephemeral cache")
  (c/su
    (cu/grepkill! cluster-db/grep-pattern)
    (c/exec :rm :-f cluster-db/pidfile)))

(defn db
  "A Jepsen DB that starts/stops one ephemeral (SINGLE-mode) Aeron Cache process
  on a single node. It reifies db/Process so the harness is happy, but the
  ephemeral backend is driven fault-free, so kill! is never invoked by a nemesis."
  []
  (reify
    db/DB
    (setup! [_ test node]
      (c/su (c/exec :mkdir :-p cluster-db/data-dir))
      (start! test node))

    (teardown! [_ test node]
      (stop! test node)
      (c/su (c/exec :rm :-rf cluster-db/data-dir cluster-db/log-file)))

    db/LogFiles
    (log-files [_ _ _]
      {cluster-db/log-file "aeron-cache.log"})

    db/Process
    (start! [_ test node]
      (start! test node))
    (kill! [_ test node]
      (stop! test node))))
