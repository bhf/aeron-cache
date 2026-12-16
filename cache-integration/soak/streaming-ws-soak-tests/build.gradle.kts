import org.gradle.api.tasks.testing.TestDescriptor
import org.gradle.api.tasks.testing.TestListener
import org.gradle.api.tasks.testing.TestResult

plugins {
    id("java")
}

// Which websocket gateway edge the soak drives, in-process. Default `javalin` (the live gateway, unchanged);
// `-PwsGateway=jooby` soaks the new ws-server-jooby module without a cutover. Both expose the same
// WebsocketApplication entry point, so no test code changes.
val wsGateway = (project.findProperty("wsGateway") as String?)?.takeIf { it.isNotBlank() } ?: "javalin"

dependencies {
    // Shared soak harness + the shared URL-streaming workload/SPI + its api deps (junit, awaitility, aeron,
    // log4j, cache-common, gateway-client).
    testImplementation(project(":cache-integration:soak:soak-common"))

    // Backend: the in-process RAFT cluster, the SBE gateway (mutation path), and the WS server
    // (subscription path under test, selected above).
    testImplementation(project(":cache-cluster"))
    testImplementation(project(":cache-aeron-gateway:aeron-gateway-server"))
    testImplementation(project(":cache-ws:ws-server-$wsGateway"))
    // ws-server-jooby's WebsocketApplication extends io.jooby.Jooby, so referencing it needs Jooby on the
    // compile classpath (the Javalin gateway's did not extend anything exported). jooby-netty brings core.
    if (wsGateway == "jooby") {
        testImplementation(libs.jooby.netty)
    }

    // SubscriptionAck / CacheUpdateEvent payload types used to parse the stream frames.
    testImplementation(project(":cache-messages-http"))

    // The soak-grade streaming-WS subscriber is built directly on OkHttp + Jackson.
    testImplementation(libs.okhttp)
    testImplementation(libs.jackson.core)

    // Cache SPI implementation so the cluster's ServiceLoader can find a CacheClientFactory.
    testRuntimeOnly(project(":cache-spi-impl:map-cache:map-cache-core"))
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.withType<JavaCompile>().configureEach {
    options.compilerArgs.add("--enable-preview")
}

tasks.test {
    useJUnitPlatform()
    jvmArgs("--enable-preview")
    jvmArgs("--add-opens", "java.base/jdk.internal.misc=ALL-UNNAMED")
    jvmArgs("--add-opens", "java.base/java.util.zip=ALL-UNNAMED")
    systemProperty("aeron.dir.delete.on.shutdown", "true")
    systemProperty("aeron.cluster.message.timeout", "30000000000")

    // One in-process cluster + gateway + WS server + client bound to fixed endpoints with static singleton
    // state; fork a fresh JVM for the suite so it cannot collide with anything else.
    setForkEvery(1)

    val soakMaxHeap = (project.findProperty("soak.maxHeap") as String?)?.takeIf { it.isNotBlank() } ?: "2g"
    doFirst { layout.buildDirectory.dir("reports/soak").get().asFile.mkdirs() }
    jvmArgs("-Xmx$soakMaxHeap")
    jvmArgs("-XX:+HeapDumpOnOutOfMemoryError")
    jvmArgs("-XX:HeapDumpPath=build/reports/soak")

    fun soakProp(name: String) = (project.findProperty(name) as String?)?.takeIf { it.isNotBlank() }
    listOf(
        "soak.durationSeconds",
        "soak.seed",
        "soak.mutationsPerRound",
        "soak.wholeCacheKeys",
        "soak.keySizeBytes",
        "soak.valueSizeBytes",
        "soak.opTimeoutSeconds",
        "soak.includeCounters",
        "soak.includeSynthetic",
        "aeron.cache.term.length"
    ).forEach { prop -> soakProp(prop)?.let { systemProperty(prop, it) } }

    failOnNoDiscoveredTests = true
    testLogging {
        events("passed", "skipped", "failed")
    }
    addTestListener(object : TestListener {
        override fun beforeSuite(suite: TestDescriptor) {}
        override fun beforeTest(testDescriptor: TestDescriptor) {}
        override fun afterTest(testDescriptor: TestDescriptor, result: TestResult) {}
        override fun afterSuite(suite: TestDescriptor, result: TestResult) {
            if (suite.parent == null) {
                logger.lifecycle(
                    "Streaming WS soak test summary: ${result.testCount} executed, " +
                        "${result.successfulTestCount} passed, ${result.failedTestCount} failed, " +
                        "${result.skippedTestCount} skipped"
                )
            }
        }
    })

    environment(loadTestEnv())
    finalizedBy("cleanTestNodes")
}

tasks.register<Delete>("cleanTestNodes") {
    delete(
        "soak_stream_ws_0",
        "soak_stream_ws_1",
        "soak_stream_ws_2"
    )
}

fun loadTestEnv(): Map<String, String> {
    val resource = sourceSets["test"]
        .resources
        .srcDirs
        .map { it.resolve("test.env") }
        .firstOrNull { it.exists() }
        ?: return emptyMap()

    return resource.readLines()
        .filter { it.isNotBlank() && !it.startsWith("#") && !it.startsWith("//") && it.contains("=") }
        .associate {
            val (key, value) = it.split("=", limit = 2)
            key.trim() to value.trim()
        }
}
