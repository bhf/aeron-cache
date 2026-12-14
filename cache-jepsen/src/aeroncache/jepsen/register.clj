(ns aeroncache.jepsen.register
  "Strict-serializable write/read register workload, checked with Elle
  (jepsen.tests.cycle.wr / elle.rw-register).

  Elle's cycle-detection checker is polynomial, so unlike Knossos it does not
  exhaust memory on long, highly concurrent histories under faults -- which is
  what made the Knossos linearizability search abort (:unknown) and wedge CI.

  We use single-operation transactions (min = max = 1): the single-item HTTP API
  is atomic per operation but offers no multi-key transaction, so a multi-mop txn
  executed as separate HTTP calls would not be atomic and Elle would flag that
  client-side artifact as a violation. One mop per txn keeps the test faithful;
  the transactional bulk-ops endpoint is the basis for a separate multi-key
  (append/rw) workload later.

  Values are unique per key (guaranteed by elle.txn/wr-txns), which is what lets
  Elle recover the write/read dependency order."
  (:require [jepsen [generator :as gen]]
            [jepsen.tests.cycle.wr :as wr]
            [aeroncache.jepsen.client :as client]))

(defn workload
  [opts]
  (let [wr-opts {:key-count          10
                 :min-txn-length     1
                 :max-txn-length     1
                 :max-writes-per-key 256
                 :consistency-models [:strict-serializable]}]
    {:client    (client/client)
     :checker   (wr/checker wr-opts)
     :generator (->> (wr/gen wr-opts)
                     (gen/stagger (/ 1 (:rate opts))))}))
