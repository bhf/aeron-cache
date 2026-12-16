# http-server-jooby

The HTTP REST gateway for the cache, built on **Jooby + Netty**. It builds the `aeroncache-http`
image and is the gateway the monolith, integration suites, profiling harness and Jepsen tests all
stand up.

It replaced an earlier Javalin + Jetty implementation. Profiling of the put path showed that ~84% of
the remaining per-request allocation lived in request routing, Jetty and response writing rather than
the cache path; moving to Jooby/Netty cut per-operation allocation by ~62–63% under identical load
(2000 req/s × 120s, 32-byte values), chiefly by eliminating Javalin's regex routing and the Jetty
request/response buffers.

## Structure

The web framework is the only moving part. Everything below it — the queued cache client agent, near
cache, egress ring buffer, reconnect coordinator, publishers, metrics and gateway info — comes from
the shared `cache-client` / `cache-common` / `cache-messages-http` modules. Only the web-framework
glue (server bootstrap, route registration and the request/response handler accessors) lives here.
The Jooby bootstrap mirrors the `sse-server-jooby` module.

- Main class: `com.bhf.aeroncache.http.application.HttpApplication`
- Static launch API: `startHTTPInterface(int port, boolean clustered)`, `main(String[])`,
  `BOUND_PORT`, `setDEFAULT_HTTP_PORT`, `setCLUSTER_TOOLS_PORT`, `statsTracker`, `allCaches`,
  `cacheToSize`, `getCachePublisher`, ...
- Routes, status codes and JSON response shapes follow `cache-http/openapi.yml` and
  `cache-http/counters-openapi.yml`.

## K8s

See the `k8s/helm/aeroncache-http` chart and `apply-k8s.sh`.
