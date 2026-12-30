pluginManagement {
    repositories {
        maven("https://maven-central.storage-download.googleapis.com/maven2/") {
            name = "MavenCentralMirror"
        }
        gradlePluginPortal()
    }
}

rootProject.name = "aeron-cache"

include("cache-spi")
include("cache-common")
include("cache-spi-impl:map-cache:map-cache-core")
include("cache-spi-impl:map-cache:map-cache-sbe")
include("cache-spi-impl:map-cache:map-cache-test")

include("cache-cluster")
include("cache-client")
include("cache-messages-http")

include("cache-http:http-server-jooby")
include("cache-http:http-fanout")
include("cache-ws:ws-server-jooby")
include("cache-sse:sse-server-jooby")
include("cache-aeron-gateway:aeron-gateway-server")
include("cache-aeron-gateway:aeron-gateway-client")
include("cache-http:http-clustertools")
include("cache-monolith")

include("cache-integration:integration-common")
include("cache-integration:integration-common-http")
include("cache-integration:integration-common-streaming")

include("cache-integration:clustered:http-integration-tests")
include("cache-integration:clustered:http-near-integration-tests")
include("cache-integration:clustered:http-dynamic-integration-tests")
include("cache-integration:clustered:ws-integration-tests")
include("cache-integration:clustered:sse-integration-tests")
include("cache-integration:clustered:streaming-near-integration-tests")
include("cache-integration:clustered:multistream-integration-tests")
include("cache-integration:clustered:multistream-restart-tests")
include("cache-integration:clustered:multistream-dynamic-integration-tests")
include("cache-integration:clustered:shutdown-integration-tests")
include("cache-integration:clustered:snapshot-capture-tests")
include("cache-integration:clustered:snapshot-restore-tests")
include("cache-integration:clustered:recording-purge-tests")
include("cache-integration:clustered:scheduled-snapshot-tests")
include("cache-integration:clustered:gateway-clustertools-tests")
include("cache-integration:clustered:aeron-counter-metrics-tests")

include("cache-integration:ephemeral:core-integration-tests")
include("cache-integration:ephemeral:dynamic-integration-tests")
include("cache-integration:ephemeral:shutdown-integration-tests")

include("cache-integration:gateway-integration-tests")

include("cache-integration:soak:soak-common")
include("cache-integration:soak:core-cache-soak-tests")
include("cache-integration:soak:streaming-soak-tests")
include("cache-integration:soak:bidi-ws-soak-tests")
include("cache-integration:soak:streaming-ws-soak-tests")
include("cache-integration:soak:sse-soak-tests")

include("cache-integration:chaos")

include("cache-integration:microbenchmarks")

include("cache-profiling:profiling-common")
include("cache-profiling:bidi-ws-gateway-profiling")
include("cache-profiling:streaming-ws-gateway-profiling")
include("cache-profiling:sse-gateway-profiling")
include("cache-profiling:http-gateway-profiling")
include("cache-profiling:aeron-gateway-profiling")
include("cache-profiling:backend-cache-profiling")
include("cache-profiling:snapshot-profiling")