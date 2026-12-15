plugins {
    id("java")
}

// Profiling orchestrator for the one-directional streaming websocket gateway. The streaming WS gateway is
// read-only, so this test also hosts (unprofiled) the SBE mutation gateway that drives writes; only the
// forked WebsocketApplication is profiled. Manually triggered via the "Gateway Profiling" workflow.
dependencies {
    testImplementation(project(":cache-profiling:profiling-common"))

    // The gateway under test (forked as a child JVM) and the backend it runs against.
    testImplementation(project(":cache-cluster"))
    testImplementation(project(":cache-ws:ws-server-javalin"))

    // The lean streaming-WS subscriber is built directly on OkHttp + Jackson.
    testImplementation(libs.okhttp)
    testImplementation(libs.jackson.core)

    // Cache SPI implementation so the forked gateway's ServiceLoader finds a CacheClientFactory / NearCacheManagerFactory.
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

    setForkEvery(1)

    val maxHeap = (project.findProperty("profile.maxHeap") as String?)?.takeIf { it.isNotBlank() } ?: "2g"
    doFirst { layout.buildDirectory.dir("reports/profiling").get().asFile.mkdirs() }
    jvmArgs("-Xmx$maxHeap")
    jvmArgs("-XX:+HeapDumpOnOutOfMemoryError")
    jvmArgs("-XX:HeapDumpPath=build/reports/profiling")

    systemProperty("log4j2.configurationFile", "log4j2.xml")

    fun profileProp(name: String) = (project.findProperty(name) as String?)?.takeIf { it.isNotBlank() }
    listOf(
        "profile.durationSeconds",
        "profile.warmupSeconds",
        "profile.backend",
        "profile.asprof",
        "profile.allocInterval",
        "profile.gatewayMaxHeap",
        "profile.cacheCount",
        "profile.keySpace",
        "profile.valueSizeBytes",
        "profile.mutationsPerSecond",
        "profile.subscribersPerCache",
        "aeron.cache.term.length"
    ).forEach { prop -> profileProp(prop)?.let { systemProperty(prop, it) } }

    failOnNoDiscoveredTests = true
    testLogging {
        events("passed", "skipped", "failed")
        showStandardStreams = true
    }

    environment(loadTestEnv())
    // The orchestrator's in-process SBE mutation gateway reads CACHE_MODE from the environment; match it to the
    // selected backend (the gateway child gets its own CACHE_MODE from the Backend).
    val backend = (project.findProperty("profile.backend") as String?)?.takeIf { it.isNotBlank() } ?: "clustered"
    environment("CACHE_MODE", if (backend.lowercase() == "ephemeral") "EPHEMERAL" else "RAFT")

    finalizedBy("cleanProfileNodes")
}

tasks.register<Delete>("cleanProfileNodes") {
    delete("profile_streaming-ws_0")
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
