(ns aeroncache.jepsen.bulk
  "Multi-key transactional workload over the atomic bulk-ops endpoint
  (`/api/v1/cache/bulkops/`), checked with Elle strict-serializability
  (jepsen.tests.cycle.wr / elle.rw-register).

  Each Elle transaction -- several read/write mops spanning possibly several keys
  -- is sent as ONE bulk request, which the cluster applies as a single RAFT
  commit: a genuine multi-key atomic transaction, with intra-transaction reads
  observing earlier writes in the same txn.

  This is the multi-key counterpart to the register workload. The register
  workload is restricted to single-mop transactions because the single-item API
  has no multi-key atomicity; executing a multi-mop txn as separate HTTP calls
  would be a client-side artifact Elle would (correctly) flag. Here the bulk
  endpoint IS atomic, so multi-mop txns are faithful -- which is what lets Elle
  detect cross-key consistency cycles (G0/G1/G2, lost update, etc.) that a
  single-key history cannot exhibit.

  Values are unique per key (guaranteed by elle.txn/wr-txns), which is what lets
  Elle recover the write/read dependency order."
  (:require [jepsen [generator :as gen]]
            [jepsen.tests.cycle.wr :as wr]
            [aeroncache.jepsen.client :as client]))

(defn workload
  [opts]
  (let [wr-opts {:key-count          10
                 :min-txn-length     1
                 :max-txn-length     4
                 :max-writes-per-key 256
                 :consistency-models [:strict-serializable]}]
    {:client    (client/bulk-client)
     :checker   (wr/checker wr-opts)
     :generator (->> (wr/gen wr-opts)
                     (gen/stagger (/ 1 (:rate opts))))}))
