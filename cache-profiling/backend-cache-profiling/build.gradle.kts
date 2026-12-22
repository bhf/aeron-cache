plugins {
    id("java")
}

// Profiling orchestrator for the backend cache. The inverse of the gateway profiles: the cache (a 1-node RAFT
// cluster node or an ephemeral cache, selected by -Pprofile.backend) is forked as a separate child JVM and is
// the thing async-profiler attaches to, while the aeron transport gateway that drives it, the shared external
// media driver and the lean binary (SBE-over-Aeron) load driver all run in this (unprofiled) orchestrator JVM.
// Load is driven exactly as the soaks drive it: a binary GatewayClient drives a read/write mix through an
// in-orchestrator GatewayApplication into the cache child. Manually triggered via the "Cache Profiling"
// workflow; not discovered by the push/PR CI.
dependencies {
    testImplementation(project(":cache-profiling:profiling-common"))

    // The cache under profile (its main is forked as a child JVM) and the gateway that drives it (hosted,
    // unprofiled, in the orchestrator).
    testImplementation(project(":cache-cluster"))
    testImplementation(project(":cache-aeron-gateway:aeron-gateway-server"))
    // GatewayApplication extends io.jooby.Jooby, so referencing it needs Jooby on the compile classpath.
    // jooby-netty brings core.
    testImplementation(libs.jooby.netty)

    // The lean load driver is the binary Aeron gateway client itself.
    testImplementation(project(":cache-aeron-gateway:aeron-gateway-client"))
    testImplementation(libs.aeron)

    // Cache SPI implementation so both the forked cache child's ServiceLoader (CacheManagerFactory) and the
    // orchestrator gateway's (CacheClientFactory) find an implementation on the inherited classpath.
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

    // Orchestrator hosts the shared external media driver and the gateway; fork a fresh JVM per suite so static
    // singleton state in the gateway cannot collide across runs.
    setForkEvery(1)

    val maxHeap = (project.findProperty("profile.maxHeap") as String?)?.takeIf { it.isNotBlank() } ?: "2g"
    doFirst { layout.buildDirectory.dir("reports/profiling").get().asFile.mkdirs() }
    jvmArgs("-Xmx$maxHeap")
    jvmArgs("-XX:+HeapDumpOnOutOfMemoryError")
    jvmArgs("-XX:HeapDumpPath=build/reports/profiling")

    // Make the orchestrator's own run progress (cache launch, warm-up, throughput) visible on the console.
    systemProperty("log4j2.configurationFile", "log4j2.xml")

    // Run parameters overridable via -Pprofile.* so the manually triggered workflow can set the capture at
    // dispatch time. Blank values are ignored so the test's defaults apply.
    fun profileProp(name: String) = (project.findProperty(name) as String?)?.takeIf { it.isNotBlank() }
    listOf(
        "profile.durationSeconds",
        "profile.warmupSeconds",
        "profile.backend",
        "profile.asprof",
        "profile.allocInterval",
        "profile.cacheMaxHeap",
        "profile.cacheCount",
        "profile.keySpace",
        "profile.valueSizeBytes",
        "profile.mutationsPerSecond",
        "profile.readRatio",
        "profile.subscriptionMode",
        "aeron.cache.term.length"
    ).forEach { prop -> profileProp(prop)?.let { systemProperty(prop, it) } }

    failOnNoDiscoveredTests = true
    testLogging {
        events("passed", "skipped", "failed")
        showStandardStreams = true
    }

    environment(loadTestEnv())
    finalizedBy("cleanProfileCacheNode")
}

tasks.register<Delete>("cleanProfileCacheNode") {
    delete(layout.buildDirectory.dir("profile-cache-node"))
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
