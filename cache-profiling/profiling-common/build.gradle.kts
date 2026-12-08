plugins {
    id("java-library")
}

// Shared gateway-profiling harness. Stands up a single shared external media driver, a backend (1-node RAFT
// cluster or ephemeral cache) embedded in the orchestrator JVM, launches the gateway under test as a separate
// child JVM (so only it is profiled), and drives async-profiler (asprof) against that child pid. Transport
// specifics (which gateway main, the load driver) live in the per-gateway modules that depend on this.
dependencies {
    api(platform(libs.junit.bom))
    api(libs.junit)
    api(libs.awaitility)

    api(libs.aeron)
    api(libs.log4j.api)
    api(libs.log4j.core)

    api(project(":cache-common"))
    api(project(":cache-cluster"))
}

tasks.withType<JavaCompile>().configureEach {
    options.compilerArgs.add("--enable-preview")
}
