# Gateway Feature Matrix

A capability map of every client-facing gateway (and the admin/infra HTTP services) against the
cache's feature set, so each gateway's capability boundaries are explicit. As it stands every
difference is intentional — see [Capability boundaries](#capability-boundaries-all-by-design) — so
the map's main use is to make those boundaries visible and to catch any *future* change that would
leave an unintended gap.

This was built by reading each gateway's registered routes / dispatched message types in source,
cross-checked against the OpenAPI / SBE specs. Where a spec and the code disagree, the **code**
wins here; see [Spec accuracy notes](#spec-accuracy-notes) at the end.

Legend: ✅ supported &nbsp;·&nbsp; ❌ not supported &nbsp;·&nbsp; ➖ not applicable by design

_Last verified against `main` on 2026-12-02._

---

## The gateways

| Gateway | Module | Transport | Interaction | Enabled by | Spec |
|---------|--------|-----------|-------------|-----------|------|
| **HTTP REST** | `cache-http/http-server-javalin` | HTTP/1.1 | Request/response | Always on (monolith) | `cache-http/openapi.yml`, `cache-http/counters-openapi.yml` |
| **WS — streaming** (connect-URL, uni-directional) | `cache-ws/ws-server-javalin` | WebSocket | Server→client stream | `WEBSOCKET_GATEWAY_ENABLED=true` | `cache-ws/ws-openapi.yaml`, `cache-ws/counters-ws-openapi.yaml` |
| **WS — bidi** (`/api/ws/v1/bidi`) | `cache-ws/ws-server-javalin` | WebSocket | Full duplex (cmd + stream) | part of the WS gateway | `cache-ws/bidi-ws-openapi.yaml` |
| **SSE — streaming** | `cache-sse/sse-server-jooby` | SSE (HTTP) | Server→client stream | `SSE_GATEWAY_ENABLED=true` | `cache-sse/sse-openapi.yaml`, `cache-sse/counters-sse-openapi.yaml` |
| **Aeron SBE gateway** | `cache-aeron-gateway/aeron-gateway-server` | Aeron (UDP/IPC) + SBE | Full duplex (cmd + stream) | `AERON_GATEWAY_ENABLED=false` | `cache-aeron-gateway/.../sbe/gateway-schema.xml` |
| **HTTP Fanout** | `cache-http/http-fanout` | HTTP/1.1 | Request/response, multi-cluster aggregation | deployment | _(none)_ |
| **Clustertools sidecar** | `cache-http/http-clustertools` | HTTP/1.1 | Internal (not client-facing) | deployment | _(none)_ |

The two **full bidirectional** gateways — **WS-bidi** and the **Aeron SBE gateway** — expose an
identical command + subscribe + bulk surface. **HTTP REST** matches their command surface (and adds
admin + near-cache management) but has no streaming. **WS-streaming** and **SSE** are
**subscribe-only**: they carry no request/response command surface at all.

---

## A. Cache (key-value) request/response commands

| Capability | HTTP REST | WS-streaming | WS-bidi | SSE | Aeron gateway |
|------------|:---------:|:------------:|:-------:|:---:|:-------------:|
| Create cache | ✅ | ❌ | ✅ | ❌ | ✅ |
| Get cache (all entries) | ✅ | ❌ | ✅ | ❌ | ✅ |
| Get item | ✅ | ❌ | ✅ | ❌ | ✅ |
| Put item | ✅ | ❌ | ✅ | ❌ | ✅ |
| Put item with TTL | ✅ | ❌ | ✅¹ | ❌ | ✅¹ |
| Patch item (JSON Merge Patch, RFC 7386) | ✅ | ❌ | ✅ | ❌ | ✅ |
| Delete item | ✅ | ❌ | ✅ | ❌ | ✅ |
| Cancel scheduled item removal | ✅ | ❌ | ✅ | ❌ | ✅ |
| Clear cache | ✅ | ❌ | ✅ | ❌ | ✅ |
| Delete cache | ✅ | ❌ | ✅ | ❌ | ✅ |
| Bulk ops (atomic batch) | ✅ | ❌ | ✅ | ❌ | ✅ |
| List caches | ✅² | ❌ | ✅³ | ❌ | ✅³ |
| Cache stats | ✅ | ❌ | ✅ | ❌ | ✅ |
| List pending timers | ✅ | ❌ | ✅ | ❌ | ✅ |

¹ TTL is a field on the add/put command rather than a separate route (REST has a dedicated
`/cache/timed/{cacheId}` route).
² Dedicated `GET /api/v1/caches` returning item counts.
³ Via the stats command (`getStats` / `GatewayStats`), which lists each cache with its counts.

---

## B. Counter request/response commands

| Capability | HTTP REST | WS-streaming | WS-bidi | SSE | Aeron gateway |
|------------|:---------:|:------------:|:-------:|:---:|:-------------:|
| Create counter cache | ✅ | ❌ | ✅ | ❌ | ✅ |
| Get counter cache (all) | ✅ | ❌ | ✅ | ❌ | ✅ |
| Get counter | ✅ | ❌ | ✅ | ❌ | ✅ |
| Put counter | ✅ | ❌ | ✅ | ❌ | ✅ |
| Put counter with TTL | ✅ | ❌ | ✅¹ | ❌ | ✅¹ |
| Increment counter | ✅ | ❌ | ✅ | ❌ | ✅ |
| Decrement counter | ✅ | ❌ | ✅ | ❌ | ✅ |
| Set counter | ✅ | ❌ | ✅ | ❌ | ✅ |
| Delete counter | ✅ | ❌ | ✅ | ❌ | ✅ |
| Cancel scheduled counter removal | ✅ | ❌ | ✅ | ❌ | ✅ |
| Clear counter cache | ✅ | ❌ | ✅ | ❌ | ✅ |
| Delete counter cache | ✅ | ❌ | ✅ | ❌ | ✅ |
| Bulk ops (may mix cache + counter) | ✅ | ❌ | ✅ | ❌ | ✅ |
| List counter caches | ✅ | ❌ | ✅² | ❌ | ✅² |
| Counter stats | ✅ | ❌ | ✅ | ❌ | ✅ |

¹ TTL carried as a command field. ² Via the counter stats command.

Counters have **no patch** operation on any gateway (patch is cache-only; see the note under
streaming).

---

## C. Streaming subscriptions

REST is request/response and carries no streaming (➖). All four streaming-capable gateways support
the same subscription shapes; they differ only in whether subscriptions can be changed **over a live
connection**.

| Capability | HTTP REST | WS-streaming | WS-bidi | SSE | Aeron gateway |
|------------|:---------:|:------------:|:-------:|:---:|:-------------:|
| Subscribe — single cache | ➖ | ✅ | ✅ | ✅ | ✅ |
| Subscribe — multiple caches | ➖ | ✅ | ✅ | ✅ | ✅ |
| Hydration (replay current state on subscribe) | ➖ | ✅ | ✅ | ✅ | ✅ |
| Key-level subscription (key filters) | ➖ | ✅ | ✅ | ✅ | ✅ |
| Full mode (whole values) | ➖ | ✅ | ✅ | ✅ | ✅ |
| Patch mode (changed fields only, cache-only) | ➖ | ✅ | ✅ | ✅ | ✅ |
| Counter subscriptions (single / multi / hydrate) | ➖ | ✅ | ✅ | ✅ | ✅ |
| **Dynamic subscribe over a live connection** | ➖ | ❌ | ✅ | ❌ | ✅ |
| **Dynamic unsubscribe over a live connection** | ➖ | ❌ | ✅ | ❌ | ✅ |
| Subscribe acknowledgement (barrier before mutating) | ➖ | ❌ | ✅ | ❌ | ✅ |

On **WS-streaming** and **SSE** the subscription is fixed by the connect URL — changing it means
opening or closing connections. Only **WS-bidi** and the **Aeron gateway** let a client add/drop
subscriptions mid-connection and multiplex them with commands over one pipe.

---

## D. Near cache

Near caching is an **optional per-interface mode** (`NEAR_CACHE_ENABLED=true`). Reads/hydration are
served from a local copy kept warm by a cluster subscription. The copy is written only on the egress
agent thread.

| Capability | HTTP REST | WS gateway | SSE gateway | Aeron gateway |
|------------|:---------:|:----------:|:-----------:|:-------------:|
| Transparent near reads on point GET | ✅ | ➖¹ | ➖¹ | ✅ |
| Hydration rides the warm local copy | ➖² | ✅ | ✅ | ✅ |
| Prime a near cache up front | ✅ | ✅ | ✅ | ❌ |
| Stop near caching a cache | ✅ | ✅ | ✅ | ❌ |
| List warm near caches | ✅ | ✅ | ✅ | ❌ |
| Near **counter** reads / hydration | ✅ | ✅ | ✅ | ✅ |
| Prime / stop / list near **counter** caches | ✅ | ✅ | ✅ | ❌ |

¹ WS/SSE have no point-read command, so "near read" shows up as warm-copy-backed hydration, not a GET.
² REST has no streaming, so there is nothing to hydrate.

The Aeron gateway serves near **reads** transparently when configured and runs the same near-cache
implementation as the HTTP interfaces. It just does not expose **prime/stop/list** as commands **over
the Aeron transport** — the SBE protocol has no such messages, so near caching on the gateway is
driven internally (warmed by subscriptions). The prime/stop/list management *commands* are surfaced
only on the HTTP interfaces (REST, WS server, SSE server). With near caching on, a point read is local-only: a miss primes the local copy and
returns not-found rather than reading through to the cluster.

---

## E. Cluster / admin / observability

Admin and cluster tooling is **HTTP-only**. The streaming gateways (WS, SSE) and the Aeron SBE
gateway carry no admin surface.

| Capability | HTTP REST | HTTP Fanout | Clustertools sidecar |
|------------|:---------:|:-----------:|:--------------------:|
| Take snapshot | ✅ | ✅ | ✅ (internal) |
| Snapshot and purge | ✅ | ✅ | ✅ (internal) |
| Snapshot info | ✅ | ✅ | ✅ (internal) |
| Shutdown cluster | ✅ | ✅ | ❌ |
| Aeron media-driver counters (per node) | ✅ | ✅ | ✅ (internal scrape) |
| Aggregated list / stats / timers across clusters | ❌ | ✅ | ❌ |
| Multi-cluster snapshot / snapshot-info / purge | ❌ | ✅ | ❌ |
| Prometheus scrape endpoint | ✅ | ✅ | ✅ |
| Liveness / readiness | ✅ | ✅ | ✅ |

The **Fanout** gateway is a multi-cluster aggregation + snapshot-admin front end: it fans list/stats/
timers reads and snapshot operations out across clusters. It has **no per-key read/write, no
bulkops, no streaming, and no near cache** — it is not a data-plane gateway for individual items.

The **Clustertools** service is an internal sidecar that the HTTP server and Fanout call; it is not
client-facing.

---

## Capability boundaries (all by design)

Every difference below is an **intentional** consequence of each gateway's role, not an accidental
omission or a bug. There are no unintended gaps in the matrix as it stands. They are listed so the
boundaries are explicit — and so that if a future requirement crosses one, it is a deliberate
decision rather than a surprise.

- **WS-streaming and SSE are subscribe-only — by design.** No create/put/patch/delete, no counter
  arithmetic, no bulk, no reads-on-demand: these are push-only fan-out transports. A client that
  needs to *mutate* uses REST, WS-bidi, or the Aeron gateway. (The two entirely-❌ command columns.)
- **No live-connection subscription management on WS-streaming and SSE — by design.** Subscriptions
  are URL-bound; changing them means reconnecting. Dynamic subscribe/unsubscribe is the reason the
  **WS-bidi** and **Aeron gateway** protocols exist.
- **No cluster admin on WS, SSE, or the Aeron gateway — by design.** Snapshot, purge, shutdown and
  driver counters are operator concerns, kept on the HTTP family (REST + Fanout + the internal
  Clustertools sidecar) rather than on data-plane client transports.
- **Near-cache management is not exposed over the Aeron transport — by design.** The functionality
  itself is present: the gateway runs the same near-cache implementation as the HTTP interfaces and
  serves near reads and warm-copy hydration transparently when configured. The SBE protocol simply
  defines no prime/stop/list messages, so on the gateway near caching is driven internally (warmed by
  subscriptions) rather than by client-issued management commands. Prime/stop/list are surfaced as
  commands only on the HTTP management endpoints.
- **Fanout is read + snapshot-admin only — by design.** It is a multi-cluster aggregation/admin front
  end, deliberately not a per-item data plane (no item read/write, streaming, or near cache).
- **Patch is cache-only, everywhere — by design.** Counters have no patch op and patch streaming mode
  is cache-only, so a counter value is never partially updated or patch-streamed.

### Parity summary

| | Commands (cache) | Commands (counter) | Streaming | Dynamic sub/unsub | Near point reads | Near mgmt | Cluster admin |
|--|:--:|:--:|:--:|:--:|:--:|:--:|:--:|
| HTTP REST | ✅ | ✅ | ➖ | ➖ | ✅ | ✅ | ✅ |
| WS-streaming | ❌ | ❌ | ✅ | ❌ | ➖ | ✅ | ❌ |
| WS-bidi | ✅ | ✅ | ✅ | ✅ | ➖ | ✅ | ❌ |
| SSE | ❌ | ❌ | ✅ | ❌ | ➖ | ✅ | ❌ |
| Aeron gateway | ✅ | ✅ | ✅ | ✅ | ✅ | ❌ | ❌ |
| Fanout | ❌ | ❌ | ❌ | ➖ | ❌ | ❌ | ✅ (multi) |

_("Near point reads" = on-demand `GET` by id/key served from the local near copy, not streaming.
WS/SSE have no point-read command (➖); their near benefit is warm-copy-backed hydration on subscribe
instead — see section D. "Near mgmt" for WS/SSE rows = the HTTP management endpoints the WS/SSE server
processes also host; the Aeron gateway's ❌ means prime/stop/list is not exposed **over the Aeron
transport** (the near-cache implementation itself runs in the gateway), not that the capability is
absent.)_

---

## Spec accuracy notes

The user asked specifically whether the OpenAPI specs can be trusted. Findings from checking each
spec against the registered routes / dispatched messages:

- **Aeron SBE schema** (`gateway-schema.xml`) — **accurate.** Every message maps to a handled
  command/subscribe/bulk path in `GatewayIngressAgent`.
- **WS specs** (`ws-openapi.yaml`, `counters-ws-openapi.yaml`, `bidi-ws-openapi.yaml`) —
  **accurate.** Routes and the bidi frame contract match the code.
- **SSE specs** (`sse-openapi.yaml`, `counters-sse-openapi.yaml`) — **accurate.**
- **HTTP specs** — **accurate.**
</content>
