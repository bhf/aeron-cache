(ns aeroncache.jepsen.core
  "CLI entrypoint. Assembles an Aeron Cache Jepsen test: the DB (RAFT members on
  the Jepsen nodes), the chosen workload's client + checker, a fault package, and
  a generator that drives the workload under faults, then heals and lets the
  cluster recover before the final reads.

      lein run test --workload register --nodes n1,n2,n3 \\
          --gateway gateway --time-limit 300 --concurrency 20

  Run `lein run test --help` for all options."
  (:require [clojure.set :as set]
            [clojure.string :as str]
            [clojure.tools.logging :refer [info]]
            [jepsen [checker :as checker]
                    [cli :as cli]
                    [generator :as gen]
                    [os :as os]
                    [tests :as tests]]
            [aeroncache.jepsen.db :as db]
            [aeroncache.jepsen.ephemeral :as ephemeral]
            [aeroncache.jepsen.nemesis :as nem]
            [aeroncache.jepsen.register :as register]
            [aeroncache.jepsen.counter :as counter]
            [aeroncache.jepsen.bulk :as bulk]))

(def workloads
  {"register" register/workload
   "counter"  counter/workload
   "bulk"     bulk/workload})

(def backends
  "Backend under test. :clustered is a 3-node RAFT cluster (faults injected);
  :ephemeral is a single unclustered SINGLE-mode node, driven fault-free -- its
  value is the consistency checker on the single-agent apply path, not fault
  tolerance a non-replicated store does not have."
  {"clustered" db/db
   "ephemeral" ephemeral/db})

(def all-faults #{:partition :kill :pause :clock})

(defn parse-faults
  [s]
  (let [faults (->> (str/split s #",")
                    (map str/trim)
                    (remove str/blank?)
                    (map keyword)
                    set)]
    (when-let [bad (seq (set/difference faults all-faults))]
      (throw (IllegalArgumentException.
               (str "Unknown fault(s): " (str/join ", " (map name bad))
                    ". Known: " (str/join ", " (map name all-faults))))))
    faults))

(def cli-opts
  "Extra CLI options on top of jepsen.cli/single-test-cmd's built-ins
  (--nodes, --concurrency, --time-limit, --test-count, ...)."
  [["-w" "--workload NAME" "Workload to run"
    :default "register"
    :validate [workloads (str "Must be one of: " (str/join ", " (keys workloads)))]]
   [nil "--backend NAME" "Backend under test: clustered (RAFT) or ephemeral (SINGLE)"
    :default "clustered"
    :validate [backends (str "Must be one of: " (str/join ", " (keys backends)))]]
   [nil "--gateway HOST" "Hostname of the shared HTTP gateway"
    :default "gateway"]
   [nil "--rate HZ" "Approx. request rate per key"
    :default 20
    :parse-fn read-string
    :validate [pos? "Must be positive"]]
   [nil "--faults FAULTS" "Comma-separated faults: partition,kill,pause,clock"
    :default #{:partition :kill}
    :parse-fn parse-faults]
   [nil "--nemesis-interval SECONDS" "Seconds between nemesis actions"
    :default 15
    :parse-fn read-string
    :validate [pos? "Must be positive"]]])

(defn aeroncache-test
  "Builds a test map from parsed CLI opts."
  [opts]
  (when (and (= "ephemeral" (:backend opts)) (seq (:faults opts)))
    (throw (IllegalArgumentException.
             (str "The ephemeral backend is a single, non-replicated, non-persistent node: "
                  "it has no consensus to partition and no durable state to survive a kill, so "
                  "faults are meaningless and rejected. Run it with --faults \"\" (the default for "
                  "the Jepsen Ephemeral workflow). Requested faults: "
                  (str/join "," (map name (sort (:faults opts))))))))
  (let [db          ((backends (:backend opts)))
        opts        (assoc opts :db db)
        workload-fn (workloads (:workload opts))
        workload    (workload-fn opts)
        nemesis     (nem/package opts)]
    (merge tests/noop-test
           opts
           {:name            (str "aeroncache-" (:backend opts) "-" (:workload opts)
                                  (when (seq (:faults opts))
                                    (str " " (str/join "," (map name (sort (:faults opts)))))))
            :pure-generators true
            :os              os/noop
            :db              db
            :client          (:client workload)
            :nemesis         (:nemesis nemesis)
            :checker         (checker/compose
                               {:perf     (checker/perf
                                            {:nemeses (:perf nemesis)})
                                :stats    (checker/stats)
                                :workload (:checker workload)})
            :generator       (gen/phases
                               (->> (:generator workload)
                                    (gen/nemesis (:generator nemesis))
                                    (gen/time-limit (:time-limit opts)))
                               (gen/log "Healing and letting the cluster recover")
                               (gen/nemesis (:final-generator nemesis))
                               (gen/sleep 15))})))

(defn -main
  [& args]
  (cli/run! (merge (cli/single-test-cmd {:test-fn  aeroncache-test
                                         :opt-spec cli-opts})
                   (cli/serve-cmd))
            args)
  ;; jepsen.cli/run! only exits the JVM on an invalid (1) or unknown (2) result;
  ;; on a valid result it returns here. Shut down the agent thread pools and exit
  ;; explicitly, otherwise lingering non-daemon threads (Clojure agents, Knossos
  ;; search workers) keep the JVM alive and `lein run` never returns -- which
  ;; hangs the CI job until its wall-clock timeout.
  (shutdown-agents)
  (System/exit 0))
