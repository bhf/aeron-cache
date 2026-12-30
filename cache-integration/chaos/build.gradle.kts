plugins {
    id("java")
}

// Chaos driver: loads an already-deployed cluster over HTTP while Litmus injects a fault, then checks
// what survived. It deploys nothing itself; see k8s/chaos/README.md for the make targets that do.
dependencies {
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit)
    testImplementation(libs.jackson.core)
    testImplementation(libs.log4j.api)

    testRuntimeOnly(libs.log4j.core)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.test {
    useJUnitPlatform()

    // Injects real faults into whatever kube context it is given, so it never runs as part of a general
    // integration test run: a scenario has to be asked for by name.
    onlyIf("chaos.scenario is set") { !(project.findProperty("chaos.scenario") as String?).isNullOrBlank() }
    outputs.upToDateWhen { false }

    systemProperty("chaos.scenarioDir", rootProject.file("k8s/chaos/scenarios").absolutePath)
    systemProperty("chaos.reportDir", layout.buildDirectory.dir("reports/chaos").get().asFile.absolutePath)

    // Any -Pchaos.* parameter reaches the test JVM; blanks are dropped so an empty dispatch input falls
    // back to the default in ChaosConfig.
    project.properties
        .filter { (name, value) -> name.startsWith("chaos.") && value?.toString()?.isNotBlank() == true }
        .forEach { (name, value) -> systemProperty(name, value.toString()) }

    testLogging {
        events("started", "passed", "skipped", "failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
        showStandardStreams = true
    }
}
