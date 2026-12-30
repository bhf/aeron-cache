# Litmus chaos tests

[LitmusChaos](https://litmuschaos.io) faults against a real Helm deployment of the clustered cache. While
clients write over HTTP, one fault is injected, and the run reports:

- how long clients could not write (the longest gap between acknowledged writes, next to the same figure
  from before the fault)
- whether every member rejoined, and how long the cluster was degraded
- whether any acknowledged write was lost or changed

This complements [Jepsen](../../cache-jepsen/README.md). Jepsen checks that histories stay consistent
under faults; this checks that the Kubernetes deployment recovers from them (rescheduled pods, new pod IPs,
persistent volumes, gateway reconnection).

## Running locally on Minikube

Needs `kubectl`, `helm`, a JDK and a Minikube profile. The default profile is `aeroncache`, as in the root
Makefile.

```bash
minikube start --cpus 4 --memory 8096 --profile aeroncache
make build-java        # build the images into Minikube
make chaos-deploy      # cluster + HTTP interface; skip if already deployed
make chaos-install     # Litmus operator and experiments
make chaos-test        # SCENARIO=leader-pod-delete by default
make chaos-uninstall   # remove Litmus, leaving the cache deployed
```

The report is written to `cache-integration/chaos/build/reports/chaos/` as `summary.md` and `summary.json`.

## Running against another cluster

Every target takes `CONTEXT` (the kube context) and `NAMESPACE`, and never falls back to the current
context:

```bash
make chaos-install chaos-test CONTEXT=my-cluster NAMESPACE=aeroncache
```

**This really kills pods.** Do not point it at a cluster whose data or availability matters.

The target needs the cache deployed from the `aeroncache-cluster` and `aeroncache-http` charts, with near
caching off (a near-cache miss is indistinguishable from a lost write), and permission to install CRDs and
cluster roles. Everything is reached through the Kubernetes API server, so no ingress, node access or
port-forward is needed. `chaos-deploy` only installs into the `aeroncache` namespace.

## Run parameters

Pass these through `CHAOS_ARGS`, e.g. `make chaos-test CHAOS_ARGS="-Pchaos.writers=8"`. The full list is in
`ChaosConfig`.

| Parameter | Default | Meaning |
|---|---|---|
| `chaos.baselineSeconds` | 20 | load before the fault, and again after recovery |
| `chaos.writers` | 4 | concurrent writers |
| `chaos.writesPerSecond` | 50 | total write rate |
| `chaos.recoveryTimeoutSeconds` | 300 | how long to wait for recovery |
| `chaos.failOnViolation` | false | fail the run on a violated check instead of only reporting it |

A run that tested nothing (the cluster was unhealthy beforehand, or the fault was not injected) always
fails.

## In CI

The **Litmus Chaos** workflow is manually triggered and runs these same targets on kind.

## Adding a scenario

1. Add a `ChaosEngine` manifest to `scenarios/`. Its name must match the file name. `${NAMESPACE}` and
   `${TARGET_PODS}` are filled in at run time.
2. Set its `aeroncache.io/chaos-target` annotation to the kind of pod to hit. `leader` is supported today;
   add others in `ChaosScenario.resolveTarget`.
3. Add its name to the `scenario` options in `.github/workflows/litmus-chaos.yml`.
