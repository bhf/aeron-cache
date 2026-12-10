# http-fanout

HTTP scatter-gather aggregator for a **multi-cache** deployment.

Several independent cache clusters each sit behind their own `http-server-javalin` gateway. The
caches are **partitioned** — a given `cacheId` lives on exactly one cluster. This module fronts all
of those gateways with a single HTTP interface that **scatters each admin/observability request to
every downstream gateway and gathers the responses back into one aggregated result with the same
JSON shape** the gateways already serve, so the UI and existing scripts get a cluster-wide view
without change.

It is a **pure HTTP aggregator**: no Aeron cluster connection, no near cache — it only makes outbound
HTTP calls to the configured gateways (see `GatewayFanoutClient`) and merges their JSON
(see `Aggregators`).

## Configuration (environment)

| Var | Default | Meaning |
|---|---|---|
| `GATEWAY_ADDRESSES` | (empty) | Comma-separated **HTTP gateway** base URLs for admin/observability fan-out, e.g. `http://aeroncache-http-a:7070,http://aeroncache-http-b:7070` |
| `GATEWAY_INFO_ADDRESSES` | `GATEWAY_ADDRESSES` | (`env` discovery) Comma-separated base URLs for the `/gatewayInfo` fleet view, **one per gateway instance across all four interfaces** (HTTP, WS, SSE, AERON) — each is the gateway's HTTP/health base URL (for the Aeron gateway, its HTTP health port). Falls back to `GATEWAY_ADDRESSES` when unset |
| `GATEWAY_INFO_DISCOVERY` | `env` | How `/gatewayInfo` targets are found: `env` (the static list above) or `k8s` (Kubernetes pod-annotation discovery) |
| `GATEWAY_INFO_DISCOVERY_NAMESPACE` | own namespace | (`k8s` discovery) Namespace to list gateway pods in |
| `GATEWAY_INFO_DISCOVERY_TTL_MS` | `10000` | (`k8s` discovery) How long a discovered pod list is cached before the next lazy refresh |
| `HTTP_PORT` | `7071` | Port the aggregator listens on |
| `CORS_ALLOWED_ORIGINS` | localhost dev origins | Allowed CORS origins |
| `REQUEST_TIMEOUT_MS` | `5000` | Per-gateway request timeout |

The set of gateways to fan out to is resolved through a `GatewayEndpointSource` (see the
`fanout.endpoints` package), so the client and handlers are unchanged whichever source is used:

- **`EnvGatewayEndpointSource`** — reads the static CSV variables above (`env` discovery).
- **`K8sAnnotationGatewayEndpointSource`** — discovers gateways from Kubernetes pod annotations
  (`k8s` discovery). It lists pods in the namespace and turns every pod annotated
  `aeroncache.io/gateway-info-scrape: "true"` into `http://<podIP>:<aeroncache.io/gateway-info-port>`,
  mirroring the annotation-based pod discovery the observability Prometheus already performs. Pod IPs
  are used directly and readiness is not required (the fleet view should still list a gateway whose
  backend is down). The list is cached for the TTL and refreshed lazily on the request path, keeping
  the last good snapshot if the API server is briefly unreachable. Requires the namespaced `list pods`
  RBAC in the chart (`rbac.create=true`) and the gateway charts' `gatewayDiscovery.enabled`.

## Aggregated endpoints

| Method | Path | Merge (partitioned topology) |
|---|---|---|
| GET | `/gatewayInfo` | fleet view: every gateway's static `/gatewayInfo` across all four interfaces, as a per-gateway list `{total, reachable, gateways: [{gateway, ok, info, error}]}` |
| GET | `/api/v1/caches` | union of every gateway's caches |
| GET | `/api/v1/counters-caches` | union |
| GET | `/api/v1/stats` | field-wise sum |
| GET | `/api/v1/counters-stats` | field-wise sum |
| GET | `/api/v1/timers` | union of pending timers |
| GET | `/api/v1/snapshot-info` | representative (first present) |
| GET | `/api/v1/aeron-counters` | every gateway's nodes flattened |
| POST | `/api/v1/snapshot` | trigger on every cluster; OK iff all succeed |
| POST | `/api/v1/snapshot-and-purge` | aggregate per-node purge results |
| POST | `/api/v1/shutdown` | shut down every cluster; OK iff all succeed |

Plus `/liveness/`, `/readiness/` and `/prometheus` (the aggregator's own metrics).

A gateway that is unreachable or errors is excluded from sums / surfaced as an unreachable
contributor rather than failing the whole request.

## Build

```
./gradlew :cache-http:http-fanout:build          # compile + unit tests
./gradlew :cache-http:http-fanout:jibDockerBuild  # build image aeroncache-http-fanout:latest
```
