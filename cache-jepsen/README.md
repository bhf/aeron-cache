# cache-jepsen

[Jepsen](https://github.com/jepsen-io/jepsen) consistency tests for the Aeron
Cache RAFT cluster. Concurrent clients generate a history of operations while a
nemesis injects **real** faults (iptables network partitions, process kills);
the recorded history is then checked for consistency violations (Elle
strict-serializability for the register workload).

This is deliberately **not** part of push/PR CI. It runs on demand via the
`Jepsen` workflow (`workflow_dispatch`), the same pattern as the `soak-*`
workflows.

## What it tests vs. the soak suites

The soak suites are single-writer, oracle-checked, and fault-free. Jepsen adds
the three things they omit: **concurrent multi-client histories**, **adversarial
faults**, and a **formal consistency checker**. A failure here means the store
admitted an outcome no valid serialization could justify — e.g. a lost
acknowledged write or a read of an un-acknowledged one across a partition or
leader change.

The register workload is checked with **Elle** (`jepsen.tests.cycle.wr`,
strict-serializable), not Knossos: Elle's cycle detection is polynomial, so it
does not exhaust memory on long, highly concurrent histories under faults the way
Knossos's exponential linearizability search does.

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

## Running locally

Requires Docker (with `compose`) and a JDK to build the jars.

```bash
cd cache-jepsen/docker
./run.sh                                   # register, partition+kill, 120s
WORKLOAD=register TIME_LIMIT=300 FAULTS=partition,kill,pause ./run.sh
NODES=n1,n2,n3,n4,n5 ./run.sh              # after adding n4/n5 to compose
```

Results (histories, Elle consistency analysis, perf plots) land in
`cache-jepsen/store/`; open `store/latest/results.edn` for the verdict.

Useful env vars: `WORKLOAD`, `TIME_LIMIT`, `CONCURRENCY`, `RATE`, `FAULTS`
(`partition,kill,pause,clock`), `NEMESIS_INTERVAL`, `NODES`, `SKIP_BUILD=1`
(reuse existing jars), `KEEP_UP=1` (leave the topology up for debugging),
`EXTRA_ARGS` (passed through to `lein run test`).

## Layout

```
project.clj                       lein project (jepsen, clj-http, cheshire)
src/aeroncache/jepsen/
  core.clj                        CLI + test assembly
  db.clj                          cluster member lifecycle over SSH
  client.clj                      HTTP gateway client (indeterminate -> :info)
  register.clj                    Elle write-read register workload + checker
  nemesis.clj                     partition / kill (pause / clock wired for later)
docker/
  node/Dockerfile                 JRE + sshd + iptables
  control/Dockerfile             Clojure + lein + gnuplot
  docker-compose.yml             control + n1..n3 + gateway
  run.sh                          build jars -> up -> test -> down
```

## Roadmap

- **counter** workload (increment/decrement, Jepsen counter checker)
- **bulk-atomic** workload over `/api/v1/cache/bulkops/` (Elle, transactional atomicity)
- `:clock` nemesis for TTL-under-skew
