(ns aeroncache.jepsen.register
  "Linearizable read/write register workload.

  Many independent keys are exercised concurrently; each key's sub-history is
  checked against Knossos's register model (the cache has no compare-and-set, so
  this is a plain read/write register, not a cas-register). A linearizability
  violation means the RAFT store exposed a value that no linearization of the
  concurrent operations could justify — e.g. a lost acknowledged write or a read
  of an un-acknowledged one across a partition or leader change."
  (:require [jepsen [checker :as checker]
                    [generator :as gen]
                    [independent :as independent]]
            [jepsen.checker.timeline :as timeline]
            [knossos.model :as model]
            [aeroncache.jepsen.client :as client]))

;; Unique, ever-increasing write values. With a tiny value domain (e.g. rand-int 5)
;; and many concurrent processes per key, identical values make a register's
;; linearization hugely ambiguous and Knossos exhausts memory. Unique values make
;; each write distinguishable, which pins its position and keeps the search
;; tractable -- without weakening the property being checked.
(def write-value (atom 0))

(defn r [_ _] {:type :invoke, :f :read,  :value nil})
(defn w [_ _] {:type :invoke, :f :write, :value (swap! write-value inc)})

(defn workload
  [opts]
  {:client    (client/client)
   :checker   (independent/checker
                (checker/compose
                  {:linear   (checker/linearizable
                               {:model     (model/register)
                                :algorithm :linear})
                   :timeline (timeline/html)}))
   :generator (independent/concurrent-generator
                5
                (range)
                (fn [_k]
                  (->> (gen/mix [r w])
                       (gen/stagger (/ 1 (:rate opts)))
                       (gen/limit 200))))})
