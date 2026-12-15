# cache-jepsen

[Jepsen](https://github.com/jepsen-io/jepsen) consistency tests for the Aeron
Cache RAFT cluster. Concurrent clients generate a history of operations while a
nemesis injects **real** faults (iptables network partitions, process kills);
the recorded history is then checked for consistency violations.

This is deliberately **not** part of push/PR CI. It runs on demand
(`workflow_dispatch`), the same pattern as the `soak-*` workflows. Each workload
has its own manually-triggered workflow — **Jepsen KV**, **Jepsen Counters** and
**Jepsen Bulk** — so each gets its own README badge and run history; all three
call the reusable `jepsen-run.yml`, where the build/run/upload steps live once.

## What it tests vs. the soak suites

The soak suites are single-writer, oracle-checked, and fault-free. Jepsen adds
the three things they omit: **concurrent multi-client histories**, **adversarial
faults**, and a **formal consistency checker**. A failure here means the store
admitted an outcome no valid serialization could justify — e.g. a lost
acknowledged write or a read of an un-acknowledged one across a partition or
leader change.

## Workloads

Pick one with `WORKLOAD=` (locally) or by running its workflow (**Jepsen KV**,
**Jepsen Counters**, **Jepsen Bulk**). Each runs against a fresh cluster and uses
its own cache, so they never share state.

| workload   | what it drives                                  | checker |
|------------|-------------------------------------------------|---------|
| `register` | single-key read/write register (single-mop txns) over the single-item KV API | **Elle** `wr`, strict-serializable |
| `counter`  | concurrent increments + reads of one distributed counter via the counters API | `jepsen.checker/counter` |
| `bulk`     | multi-key transactions (multi-mop txns) over the atomic bulk-ops endpoint | **Elle** `wr`, strict-serializable |

The two register-family workloads are checked with **Elle**
(`jepsen.tests.cycle.wr`, strict-serializable), not Knossos: Elle's cycle
detection is polynomial, so it does not exhaust memory on long, highly concurrent
histories under faults the way Knossos's exponential linearizability search does.

`register` restricts itself to single-mop transactions: the single-item API is
atomic per operation but has no multi-key atomicity, so a multi-mop txn run as
separate HTTP calls would be a client-side artifact Elle would (correctly) flag.
`bulk` is the multi-key counterpart — the bulk-ops endpoint applies every
operation in one RAFT commit, so multi-mop txns are atomic and faithful, which is
what lets Elle detect cross-key cycles (G0/G1/G2, lost update) a single-key
history cannot exhibit.

`counter` increments only — `jepsen.checker/counter` assumes the value increases
monotonically and rejects a counter that goes negative, so decrements are left to
the integration tests. It must also pre-seed its counter key: increment/set
return `UNKNOWN_KEY` on a missing key rather than creating it, so each worker's
`setup!` seeds the key to 0. Jepsen completes all client `setup!` before the
generator starts, so every seed lands before any add — no seed can reset a
counter mid-run.

### Concurrency is CPU-bound

The topology runs four Aeron JVMs (3 cluster members + 1 gateway) on one host,
each with its own media driver. To stop them starving each other on a CI runner,
the cluster and gateway run with `-Daeron.threading.mode=SHARED` and
`IDLE_STRATEGY=backoff`. Even so, the single HTTP gateway serialises cluster
requests through one agent, so useful concurrency is limited — **8 workers is a
safe default**; much higher starves the gateway and shows up as request
timeouts (reported, correctly, as `:info`/`:fail`), not as consistency
violations. Higher concurrency would need a gateway per node or the Aeron SBE
gateway (both planned).

## Topology

| role      | what it is                                        | faults? |
|-----------|---------------------------------------------------|---------|
| `n1..n3`  | RAFT cluster members (Jepsen "nodes")             | yes — partitioned / killed |
| `gateway` | one shared HTTP gateway (Aeron cluster client)    | no      |
| `control` | runs the test, SSHes to the nodes                 | n/a     |

The gateway embeds an Aeron cluster client that always talks to the **leader**
and fails over on leader change, so there is one logical client-of-the-cluster
regardless of worker-thread count. Co-locating a gateway per node would not give
per-node reads (there are none) — it would only add gateway-side failover, which
is a planned follow-up.

The cluster + gateway **fat jars are bind-mounted** from the host's freshly built
`build/libs`; the images carry only the runtime (JRE + sshd + iptables). Jepsen's
`db.clj` owns the topology and starts/stops/kills the cluster member over SSH.

## Ephemeral backend (fault-free)

`BACKEND=ephemeral` runs the same workloads against the **unclustered**
(SINGLE-mode) cache instead of the RAFT cluster. It is the same
`cache-cluster-*-all.jar`, launched with `CACHE_MODE=SINGLE` so
`CacheNodeApplication` dispatches to `EphemeralCacheApplication`; the gateway is
configured in SINGLE mode with `EPHEMERAL_*` pointing at the single cache node.

This backend is driven **fault-free** — there is no nemesis, and `core.clj`
rejects a non-empty `--faults` for it. That is deliberate, not a gap: a single,
non-replicated, **non-persistent** node has no fault tolerance to check. A
partition needs a second node; a process kill against an ephemeral store is total
data loss *by design*, not a safety violation. What Jepsen still adds over the
single-writer, oracle-checked soak suites is the part that does apply here:
**concurrent multi-client histories** checked by a **formal consistency checker**.

The question it answers is whether the single egress agent that applies every
operation — the one the gateway/ephemeral path collapses onto — keeps concurrent
histories **strict-serializable** (`register`, `bulk`) or **monotonic**
(`counter`). `bulk` is the most ephemeral-specific: on the cluster a bulk txn's
atomicity is enforced by the RAFT commit boundary, but ephemeral has no consensus,
so multi-key atomicity comes purely from the single agent applying the whole
multi-mop txn as one unit.

All three workloads run as a matrix under the single **Jepsen Ephemeral**
workflow/badge (green only if every workload passes), each against its own fresh
single-node topology (`docker-compose-ephemeral.yml`).

## Running locally

Requires Docker (with `compose`) and a JDK to build the jars.

```bash
cd cache-jepsen/docker
./run.sh                                   # register, partition+kill, 120s
WORKLOAD=counter TIME_LIMIT=300 ./run.sh   # counter under partition+kill
WORKLOAD=bulk FAULTS=partition,kill,pause ./run.sh
NODES=n1,n2,n3,n4,n5 ./run.sh              # after adding n4/n5 to compose
BACKEND=ephemeral ./run.sh                 # single SINGLE-mode node, fault-free
BACKEND=ephemeral WORKLOAD=bulk ./run.sh   # ephemeral multi-key atomicity
```

Results (histories, Elle consistency analysis, perf plots) land in
`cache-jepsen/store/`; open `store/latest/results.edn` for the verdict.

Useful env vars: `BACKEND` (`clustered` or `ephemeral`), `WORKLOAD`,
`TIME_LIMIT`, `CONCURRENCY`, `RATE`, `FAULTS`
(`partition,kill,pause,clock`; empty/ignored for `ephemeral`), `NEMESIS_INTERVAL`,
`NODES`, `SKIP_BUILD=1`
(reuse existing jars), `KEEP_UP=1` (leave the topology up for debugging),
`EXTRA_ARGS` (passed through to `lein run test`).

## Layout

```
project.clj                       lein project (jepsen, clj-http, cheshire)
src/aeroncache/jepsen/
  core.clj                        CLI + test assembly (--backend clustered|ephemeral)
  db.clj                          cluster member lifecycle over SSH
  ephemeral.clj                   single SINGLE-mode node lifecycle (fault-free)
  client.clj                      HTTP gateway clients (indeterminate -> :info)
  register.clj                    Elle write-read register workload (single-mop)
  counter.clj                     counter workload + jepsen.checker/counter
  bulk.clj                        Elle multi-key txns over the bulk-ops endpoint
  nemesis.clj                     partition / kill (pause / clock wired for later)
docker/
  node/Dockerfile                 JRE + sshd + iptables
  control/Dockerfile             Clojure + lein + gnuplot
  docker-compose.yml             control + n1..n3 + gateway (clustered)
  docker-compose-ephemeral.yml   control + single cache node + gateway (ephemeral)
  run.sh                          build jars -> up -> test -> down (BACKEND-aware)
```

## Roadmap

- `:clock` nemesis for TTL-under-skew
- gateway-per-node or Aeron SBE gateway to lift the CPU-bound concurrency ceiling
