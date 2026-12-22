plugins {
    id("java")
}

// Profiling orchestrator for the clustered backend's snapshot machinery. Like backend-cache-profiling the cache
// is forked as a separate child JVM that async-profiler sees, while the gateway, the shared external media
// driver and the binary load driver run in this (unprofiled) orchestrator. -Pprofile.snapshotMode selects what
// is captured: TAKE loops cluster snapshots across the window with the profiler attached (onTakeSnapshot);
// LOAD relaunches a seeded, snapshotted node with the profiler as a startup -agentpath agent so cold
// onStart -> loadSnapshot recovery is captured. Manually triggered via the "Snapshot Profiling" workflow; not
// discovered by the push/PR CI.
dependencies {
    testImplementation(project(":cache-profiling:profiling-common"))

    // The cache under profile (its main is forked as a child JVM) and the gateway that drives it (hosted,
    // unprofiled, in the orchestrator).
    testImplementation(project(":cache-cluster"))
    testImplementation(project(":cache-aeron-gateway:aeron-gateway-server"))
    // GatewayApplication extends io.jooby.Jooby, so referencing it needs Jooby on the compile classpath.
    // jooby-netty brings core.
    testImplementation(libs.jooby.netty)

    // The lean load driver is the binary Aeron gateway client itself; aeron also provides io.aeron.cluster.
    // ClusterTool, which SnapshotTrigger calls in process to request snapshots and seed the recording log.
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

    // Make the orchestrator's own run progress (cache launch, seed, snapshot rounds) visible on the console.
    systemProperty("log4j2.configurationFile", "log4j2.xml")

    // Run parameters overridable via -Pprofile.* so the manually triggered workflow can set the capture at
    // dispatch time. Blank values are ignored so the test's defaults apply.
    fun profileProp(name: String) = (project.findProperty(name) as String?)?.takeIf { it.isNotBlank() }
    listOf(
        "profile.snapshotMode",
        "profile.durationSeconds",
        "profile.backend",
        "profile.asprof",
        "profile.asprofLib",
        "profile.allocInterval",
        "profile.cacheMaxHeap",
        "profile.cacheCount",
        "profile.keySpace",
        "profile.valueSizeBytes",
        "profile.snapshotRounds",
        "profile.snapshotDurabilityTimeoutSeconds",
        "profile.seedRecordingLogFromSnapshot",
        "aeron.cache.term.length"
    ).forEach { prop -> profileProp(prop)?.let { systemProperty(prop, it) } }

    failOnNoDiscoveredTests = true
    testLogging {
        events("passed", "skipped", "failed")
        showStandardStreams = true
    }

    environment(loadTestEnv())
    finalizedBy("cleanProfileSnapshotNode")
}

tasks.register<Delete>("cleanProfileSnapshotNode") {
    delete(layout.buildDirectory.dir("profile-snapshot-node"))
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
