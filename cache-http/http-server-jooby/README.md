# http-server-jooby

A drop-in reimplementation of the HTTP REST gateway (`http-server-javalin`) on **Jooby + Netty**
instead of Javalin + Jetty. Profiling of the put path showed that ~84% of the remaining
per-request allocation lived in request routing, Jetty and response writing rather than the cache
path, so this module exists to evaluate Jooby/Netty as the HTTP server for the gateway.

## Relationship to `http-server-javalin`

This module deliberately keeps the **same package names, class names, static entry points and HTTP
contract** as `http-server-javalin`:

- Main class: `com.bhf.aeroncache.http.application.HttpApplication`
- Static launch API: `startHTTPInterface(int port, boolean clustered)`, `main(String[])`,
  `BOUND_PORT`, `setDEFAULT_HTTP_PORT`, `setCLUSTER_TOOLS_PORT`, `statsTracker`, `allCaches`,
  `cacheToSize`, `getCachePublisher`, ...
- Routes, status codes and JSON response shapes are unchanged.

Everything below the web framework — the queued cache client agent, near cache, egress ring
buffer, reconnect coordinator, publishers, metrics and gateway info — is identical to the Javalin
module and comes from the shared `cache-client` / `cache-common` / `cache-messages-http` modules.
Only the web-framework glue (server bootstrap, route registration and the request/response handler
accessors) differs. The Jooby bootstrap mirrors the already-in-production `sse-server-jooby` module.

Because the identifiers match, the eventual cutover is a one-line swap of the Gradle coordinate
`:cache-http:http-server-javalin` → `:cache-http:http-server-jooby` in each consumer, with no source
changes in the monolith, integration suites or profiling harness.

## Migration status

- **This module** builds the image `aeroncache-http-jooby` so it coexists with the live
  `aeroncache-http` (Javalin) image during evaluation.
- The HTTP integration suite is run against this image by the `HTTP Jooby` CI workflow, which
  re-tags `aeroncache-http-jooby` as `aeroncache-http` and runs the existing container-based HTTP
  tests unchanged.
- At cutover the Jib image name here becomes `aeroncache-http`, consumers repoint to this module and
  the Javalin module is retired. Deployment names (docker-compose service, Helm `aeroncache-http`
  chart, TestContainers `getImageName("aeroncache-http")`) do not change.

## K8s

Deployment is identical to `http-server-javalin` — see that module's README and the
`k8s/helm/aeroncache-http` chart. The only difference during evaluation is the image name.
