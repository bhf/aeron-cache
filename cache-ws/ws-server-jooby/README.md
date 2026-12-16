# ws-server-jooby

A websocket interface to Aeron Cache for subscribing to cache updates and driving the full cache/counter
command surface over a single bidirectional connection.

Built on **Jooby + Netty**, and the sibling of the Jooby HTTP (`http-server-jooby`) and SSE
(`sse-server-jooby`) gateways. It builds the `aeroncache-ws` image and is the WS gateway the monolith,
integration suites, profiling harness and soaks all stand up. It replaced an earlier Javalin + Jetty
implementation. The cache-side plumbing is shared with the sibling gateways - one queued single-agent cache
client (an inbound command queue plus a response ring buffer, decoded on a single agent thread) fronts the
subscription services, their observers and the near cache - so only the transport glue lives here.

### Routes

- `GET /api/ws/v1/cache/{cacheId}` (and `.../caches/{cacheIds}`, `.../cache/hydrate/{cacheId}`,
  `.../caches/hydrate/{cacheIds}`) - one-directional cache subscriptions, optionally hydrating.
- `GET /api/ws/v1/counter/...` / `.../counters/...` - the same for counter caches.
- `GET /api/ws/v1/bidi` - the bidirectional endpoint carrying the full command surface plus dynamic
  subscribe/unsubscribe, correlated per request.
- `GET /liveness/`, `/readiness/`, `/prometheus`, `/gatewayInfo`, and (when the near cache is enabled) the
  `/api/v1/near/...` management routes.

### Websocket configuration (`application.conf`)

Jooby's websocket defaults are tuned for this gateway in [`application.conf`](src/main/resources/application.conf):

- `websocket.maxSize = 16777216` - max inbound frame size (16MB), raised from Jooby's 128K default so bulk
  and large-value BIDI frames fit. Netty applies it as the decoder's `maxFramePayloadLength`.
- `websocket.idleTimeout = 24h` - reader-idle timeout before Netty closes a connection. Jooby/Netty does not
  send server-side pings, so this is set well above any expected client silence (any inbound frame, a client
  ping included, resets it). Override with `-Dwebsocket.idleTimeout=...`.

### Serialization

The hot, flat streaming frames (`CacheUpdateEvent` on the one-directional routes, `BidiStreamUpdate`,
`BidiCommandResponse` and `BidiError` on the bidi route) are written straight to a recycler-pooled streaming
JSON generator by `WsJsonEncoder`, skipping Jackson databinding - the same approach, and for the same reason,
as the HTTP gateway's `JsonResponseEncoder`. The batched/collection frames (entries, stats, timers, bulk and
the acks) fall back to databinding, byte-for-byte identical. `WsJsonEncoderTest` pins the parity.

### How to Run

```bash
kubectl apply -f k8s/serviceaccount.yml
kubectl apply -f k8s/configmap.yml
kubectl apply -f k8s/deployment-statefulset.yml
kubectl apply -f k8s/service-lb.yml
```
