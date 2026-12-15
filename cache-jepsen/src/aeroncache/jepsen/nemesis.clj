(ns aeroncache.jepsen.nemesis
  "Fault injection, built from jepsen.nemesis.combined's building blocks.

  We deliberately do NOT use nemesis.combined/nemesis-package: it always builds
  all five sub-packages (partition, packet, file-corruption, clock, db) and runs
  every one's setup!, so even a partition+kill run would try to install the
  bitflip tool for file corruption. Instead we compose only the packages for the
  faults actually requested.

  First cut enables :partition (real iptables partitions between RAFT members)
  and :kill (SIGKILL a member, then restart it). Both exercise leader loss and
  re-election, which is where a RAFT store is most likely to lose or expose an
  uncommitted write. :pause / :clock / :packet are wired through so they can be
  enabled from the CLI later without code changes.

  :primaries targets are omitted because they require the db to implement
  db/Primary (leader discovery), which this db does not yet; random :one/:all
  kills and :majority partitions still force re-election."
  (:require [jepsen [nemesis :as nemesis]]
            [jepsen.nemesis.combined :as nc]))

(defn- composed-package
  "Compose only the sub-packages for the requested (non-empty) faults."
  [opts]
  (let [faults (:faults opts)
        base   {:db        (:db opts)
                :nodes     (:nodes opts)
                :faults    faults
                :interval  (:nemesis-interval opts)
                :partition {:targets [:one :majority :majorities-ring]}
                :kill      {:targets [:one :all]}
                :pause     {:targets [:one :all]}}
        packages (cond-> []
                   (contains? faults :partition)
                   (conj (nc/partition-package base))

                   (some faults [:kill :pause])
                   (conj (nc/db-package base))

                   (contains? faults :clock)
                   (conj (nc/clock-package base))

                   (contains? faults :packet)
                   (conj (nc/packet-package base)))]
    (nc/compose-packages packages)))

(defn package
  "Returns a composed nemesis-package {:nemesis :generator :final-generator :perf}
  for exactly the requested faults. Requires opts to carry :db, :nodes, :faults
  and :nemesis-interval.

  With no faults requested (the fault-free ephemeral path) there is nothing to
  compose, so return an explicit noop package rather than an empty composition:
  a noop nemesis and nil generators, which the gen/nemesis wrappers in core.clj
  treat as 'emit no nemesis ops'."
  [opts]
  (if (empty? (:faults opts))
    {:nemesis         nemesis/noop
     :generator       nil
     :final-generator nil
     :perf            #{}}
    (composed-package opts)))
