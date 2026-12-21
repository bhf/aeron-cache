plugins {
    id("java")
}

// Profiling orchestrator for the Aeron transport gateway. The test is NOT the thing being profiled: it stands
// up the backend + shared external media driver, forks the GatewayApplication gateway as a separate child JVM,
// drives a lean binary (SBE-over-Aeron) read/write load against it and runs async-profiler on that child pid.
// Like the other gateways the Aeron gateway is its own cluster client, so load is driven directly by a binary
// GatewayClient (no SBE mutation gateway). Manually triggered via the "Gateway Profiling" workflow; not
// discovered by the push/PR CI.
dependencies {
    testImplementation(project(":cache-profiling:profiling-common"))

    // The gateway under test (its main is forked as a child JVM) and the backend it runs against.
    testImplementation(project(":cache-cluster"))
    testImplementation(project(":cache-aeron-gateway:aeron-gateway-server"))
    // GatewayApplication extends io.jooby.Jooby, so referencing it needs Jooby on the compile classpath.
    // jooby-netty brings core.
    testImplementation(libs.jooby.netty)

    // The lean load driver is the binary Aeron gateway client itself.
    testImplementation(project(":cache-aeron-gateway:aeron-gateway-client"))
    testImplementation(libs.aeron)

    // Cache SPI implementation so the forked gateway's ServiceLoader can find a CacheClientFactory /
    // NearCacheManagerFactory on the inherited classpath.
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

    // Orchestrator hosts the shared external media driver and the backend; fork a fresh JVM per suite so static
    // singleton state in the apps cannot collide across runs.
    setForkEvery(1)

    val maxHeap = (project.findProperty("profile.maxHeap") as String?)?.takeIf { it.isNotBlank() } ?: "2g"
    doFirst { layout.buildDirectory.dir("reports/profiling").get().asFile.mkdirs() }
    jvmArgs("-Xmx$maxHeap")
    jvmArgs("-XX:+HeapDumpOnOutOfMemoryError")
    jvmArgs("-XX:HeapDumpPath=build/reports/profiling")

    // Make the orchestrator's own run progress (gateway launch, warm-up, throughput) visible on the console.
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
        "profile.gatewayMaxHeap",
        "profile.cacheCount",
        "profile.keySpace",
        "profile.valueSizeBytes",
        "profile.mutationsPerSecond",
        "profile.readRatio",
        "profile.clientCount",
        "aeron.cache.term.length"
    ).forEach { prop -> profileProp(prop)?.let { systemProperty(prop, it) } }

    failOnNoDiscoveredTests = true
    testLogging {
        events("passed", "skipped", "failed")
        showStandardStreams = true
    }

    environment(loadTestEnv())
    finalizedBy("cleanProfileNodes")
}

tasks.register<Delete>("cleanProfileNodes") {
    delete("profile_aeron_gateway_0")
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
