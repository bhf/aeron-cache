(ns aeroncache.jepsen.db
  "Lifecycle of an Aeron Cache RAFT cluster member on a Jepsen DB node.

  The cluster fat jar (cache-cluster-*-all.jar) is not baked into the node image;
  it is bind-mounted into `dir` from the host's freshly-built build/libs, so the
  image carries only the runtime (JRE + sshd + iptables) and the thing-under-test
  is whatever Gradle just produced.

  This DB owns the topology: it derives CLUSTER_NODE (the node's index in
  test :nodes) and CLUSTER_ADDRESSES (the comma-joined node list) itself, rather
  than relying on container env surviving the ssh session. Node i binds the
  hostname at index i of CLUSTER_ADDRESSES, so the Jepsen node names must equal
  the containers' hostnames (n1, n2, ...)."
  (:require [clojure.string :as str]
            [clojure.tools.logging :refer [info]]
            [jepsen [control :as c]
                    [db :as db]]
            [jepsen.control.util :as cu]))

(def dir "/opt/aeron-cache")
(def data-dir "/var/lib/aeron-cache")
(def log-file "/var/log/aeron-cache.log")
(def pidfile "/var/run/aeron-cache.pid")
(def java-bin "/opt/java/openjdk/bin/java")
(def jar-glob "cache-cluster-*-all.jar")
(def grep-pattern "cache-cluster-.*-all.jar")

;; Co-locating several Aeron JVMs on one host (3 cluster members + the gateway)
;; means several media drivers. Their default busy-spin threading starves CPU on
;; a constrained runner, so the gateway agent misses deadlines and requests time
;; out even without faults. SHARED driver threading + a backoff idle strategy cut
;; the spinning thread count dramatically, which is what lets the stack run with
;; useful concurrency in CI. Correctness is unaffected -- these are performance
;; knobs, and SHARED mode is a supported Aeron configuration.
(def aeron-low-cpu-env
  (str "IDLE_STRATEGY=backoff "
       "JDK_JAVA_OPTIONS='-Daeron.threading.mode=SHARED'"))

(defn node-index
  "This node's RAFT index: its position in the ordered node list."
  [test node]
  (.indexOf (vec (:nodes test)) node))

(defn cluster-addresses
  [test]
  (str/join "," (:nodes test)))

(defn jar-path
  "Resolve the bind-mounted cluster fat jar to a concrete path on the node."
  []
  (str/trim (c/exec "bash" "-c" (str "ls -1 " dir "/" jar-glob " | head -1"))))

(defn start!
  [test node]
  (let [idx   (node-index test node)
        addrs (cluster-addresses test)
        jar   (jar-path)]
    (info node "starting cluster member" idx "of" addrs)
    (c/su
      (cu/start-daemon!
        {:chdir dir :logfile log-file :pidfile pidfile}
        "/bin/bash" "-c"
        (str "export CLUSTER_NODE=" idx
             " CLUSTER_ADDRESSES=" addrs
             " CACHE_MODE=RAFT"
             " CACHE_DATA_DIR=" data-dir
             " " aeron-low-cpu-env
             "; exec " java-bin
             " --enable-preview"
             " --add-opens=java.base/jdk.internal.misc=ALL-UNNAMED"
             " -jar " jar)))))

(defn stop!
  [_test node]
  (info node "killing cluster member")
  (c/su
    (cu/grepkill! grep-pattern)
    (c/exec :rm :-f pidfile)))

(defn db
  "A Jepsen DB that starts/stops one Aeron Cache RAFT member per node, and
  supports the :kill nemesis fault (SIGKILL + restart)."
  []
  (reify
    db/DB
    (setup! [this test node]
      (c/su (c/exec :mkdir :-p data-dir))
      (start! test node))

    (teardown! [this test node]
      (stop! test node)
      (c/su (c/exec :rm :-rf data-dir log-file)))

    db/LogFiles
    (log-files [_ _ _]
      {log-file "aeron-cache.log"})

    ;; jepsen.nemesis.combined gates :kill op emission on db/Process (not the
    ;; older db/Kill), so this reifies Process; both share start!/kill!.
    db/Process
    (start! [_ test node]
      (start! test node))
    (kill! [_ test node]
      (stop! test node))))
