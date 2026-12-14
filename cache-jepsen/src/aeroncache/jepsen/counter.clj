(ns aeroncache.jepsen.counter
  "Counter workload: concurrent increments of a single distributed counter,
  interleaved with reads, checked with `jepsen.checker/counter`.

  The checker verifies every read lies within the bounds implied by the adds that
  could have been applied when it ran: at least the sum of adds that completed
  (:ok) before the read began, at most the sum that additionally includes every
  add still in flight or of unknown outcome (:info). A read outside that window --
  e.g. a lost acknowledged increment across a leader change, or a value reflecting
  an add that never acknowledged -- is a violation.

  Increments only, no decrements: `jepsen.checker/counter` assumes the counter
  increases monotonically and asserts the value never goes negative. The decrement
  endpoint is covered by the integration tests instead; the client's `add-counter!`
  still routes by sign so a monotonic-decrement workload could reuse it."
  (:require [jepsen [checker :as checker]
                    [generator :as gen]]
            [aeroncache.jepsen.client :as client]))

(defn- rand-delta
  "A positive delta in [1, 5] (increments only -- see the ns docstring)."
  []
  (inc (rand-int 5)))

(def ^:private adds
  (map (fn [_] {:f :add, :value (rand-delta)}) (range)))

(def ^:private reads
  (repeat {:f :read}))

(defn workload
  [opts]
  {:client    (client/counter-client)
   :checker   (checker/counter)
   :generator (->> (gen/mix [adds reads])
                   (gen/stagger (/ 1 (:rate opts))))})
