import org.gradle.testing.jacoco.plugins.JacocoPluginExtension
import org.gradle.testing.jacoco.tasks.JacocoReport

plugins{
    alias(libs.plugins.lombok)
    application
    jacoco
}

val appVersion = project.version.toString()
val dockerRegistry = project.findProperty("dockerRegistry")?.toString() ?: ""
val agronaVersion = libs.versions.agrona.get()

// JaCoCo version, shared by the per-module toolVersion (below) and the integration agent/CLI jars.
val jacocoVersion = "0.8.15"

// The JaCoCo agent (:runtime is the runnable -javaagent jar) and CLI (:nodeps is self-contained),
// resolved once at the root and handed to the integration harness, which copies them into the
// backend containers to collect in-container coverage. Non-transitive: we want just the two jars.
val jacocoAgentRuntime by configurations.creating { isTransitive = false }
val jacocoCliRuntime by configurations.creating { isTransitive = false }

dependencies {
    jacocoAgentRuntime("org.jacoco:org.jacoco.agent:$jacocoVersion:runtime")
    jacocoCliRuntime("org.jacoco:org.jacoco.cli:$jacocoVersion:nodeps")
}

allprojects {
    group = "com.bhf.aeroncache"
    version = appVersion
    
    apply { from("$rootDir/gradle/lombok.gradle") }

    repositories {
        maven("https://maven-central.storage-download.googleapis.com/maven2/") {
            name = "MavenCentralMirror"
        }
        mavenCentral()
    }

    configurations.configureEach {
        resolutionStrategy.eachDependency {
            if (requested.group == "org.agrona" && requested.name == "agrona") {
                useVersion(agronaVersion)
                because("sbe-tool's version range would list agrona versions from Maven Central")
            }
        }
    }

    plugins.withType<JavaPlugin> {
        extensions.configure<JavaPluginExtension> {
            toolchain {
                languageVersion.set(JavaLanguageVersion.of(25))
            }
        }
    }
}

val skipIntegrationTests = project.findProperty("skipIntegrationTests")?.toString()?.replace(";", "")?.toBoolean() ?: false
val jibOnBuild = project.findProperty("jibDockerOnBuild")?.toString()?.replace(";", "")?.toBoolean() ?: false

abstract class TestLock : BuildService<BuildServiceParameters.None>

val testLock = gradle.sharedServices.registerIfAbsent("testLock", TestLock::class.java) {
    maxParallelUsages.set(1)
}

subprojects {
    tasks.withType<Test>().configureEach {
        systemProperty("aeroncache.image.tag", appVersion)
        systemProperty("aeroncache.image.registry", dockerRegistry)

        // Forward any -Daeroncache.* properties (e.g. externalEnv + interface host/port used to point
        // the integration tests at an already-running backend) and -Dsnapshot.* properties (used by
        // the snapshot capture/restore harness to control the artifact path, version and source) from
        // the Gradle JVM to the test JVM.
        System.getProperties().forEach { key, value ->
            val name = key.toString()
            if (name.startsWith("aeroncache.") || name.startsWith("snapshot.")) {
                systemProperty(name, value.toString())
            }
        }

        // When running against an external (already-running) backend - e.g. the helm-ci kind cluster -
        // log each test as it starts so that, if a test blocks (streaming .join(), a socket read with
        // no timeout, ...), the last "STARTED" line in the CI log names the exact culprit.
        if (System.getProperty("aeroncache.integration.externalEnv")?.toBoolean() == true) {
            testLogging {
                events("started", "passed", "failed", "skipped")
                exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
                showStandardStreams = true
            }
        }

        if (project.path.startsWith(":cache-integration:")) {
            enabled = !skipIntegrationTests
            // The soak suites run a fully in-process cluster + gateway + client (no containers), so they
            // must not drag in the jib image builds that the container-based integration suites require.
            val inProcessOnly = project.path.startsWith(":cache-integration:soak:")
            if (!skipIntegrationTests && jibOnBuild && !inProcessOnly) {
                dependsOn(":cache-http:http-server-jooby:jibDockerBuild")
                dependsOn(":cache-http:http-clustertools:jibDockerBuild")
                dependsOn(":cache-sse:sse-server-jooby:jibDockerBuild")
                dependsOn(":cache-ws:ws-server-jooby:jibDockerBuild")
                dependsOn(":cache-cluster:jibDockerBuild")
                dependsOn(":cache-monolith:jibDockerBuild")
            }
        }

        if (project.path.startsWith(":cache-profiling:")) {
            // Gateway-profiling suites stand up a backend, media driver and a forked gateway just like the
            // integration suites, so they are off unless -PskipIntegrationTests=false (the "Gateway Profiling"
            // workflow sets it); the default push/PR unit-test run skips them.
            enabled = !skipIntegrationTests

            // Forward every -Pprofile.* run parameter (plus the Aeron term-length override) to the profiling JVM
            // as a system property, so the manually triggered workflows can set any knob at dispatch time without
            // a per-module allowlist. Blank values are skipped so an empty dispatch input falls back to the
            // test's default (see ProfileProps).
            project.properties
                .filter { (name, value) ->
                    (name.startsWith("profile.") || name == "aeron.cache.term.length") &&
                        value?.toString()?.isNotBlank() == true
                }
                .forEach { (name, value) -> systemProperty(name, value.toString()) }
        }

        if (project.path.startsWith(":cache-integration:clustered:") ||
            project.path.startsWith(":cache-integration:ephemeral:") ||
            project.path.startsWith(":cache-integration:soak:") ||
            project.path.startsWith(":cache-profiling:") ||
            project.path == ":cache-integration:gateway-integration-tests") {
            maxParallelForks = 1
            usesService(testLock)
        }
    }
}

// --- Unit-test coverage (JaCoCo) ---------------------------------------------------------------
// Applied to every Java subproject so each module emits its own coverage report. JaCoCo attributes
// covered lines to the classfiles that ran, so a per-module report measures that module's own unit
// tests. Running with -PskipIntegrationTests=true (the default) disables the cache-integration test
// tasks, so no integration exec data is produced and the coverage picture stays unit-only.
//
// toolVersion 0.8.15: 0.8.14 is the first JaCoCo that can read Java 25 class files (major version 69);
// older releases fail with "Unsupported class file major version 69". Bump when the JDK toolchain moves.
subprojects {
    plugins.withType<JavaPlugin> {
        apply(plugin = "jacoco")

        configure<JacocoPluginExtension> {
            toolVersion = jacocoVersion
        }

        tasks.withType<JacocoReport>().configureEach {
            // XML is the machine-readable source for the coverage dashboard; HTML is for humans.
            reports {
                xml.required.set(true)
                html.required.set(true)
                csv.required.set(false)
            }
        }
    }
}

// --- Integration coverage (JaCoCo, in-container) -----------------------------------------------
// The clustered/ephemeral integration suites run the production code inside backend containers, so
// JaCoCo on the test task cannot see it. Opt in with -PcoverageIt: the harness (IntegrationCoverage)
// injects the agent into each container and dumps exec data to <module>/build/jacoco-it. These are
// the only TestContainers-based suites (gateway + soak run in-process), so the selector below is
// exactly the set that produces container coverage.
subprojects {
    val isTestContainersModule = project.path.startsWith(":cache-integration:clustered:") ||
        project.path.startsWith(":cache-integration:ephemeral:")

    if (isTestContainersModule) {
        tasks.withType<Test>().configureEach {
            if (project.hasProperty("coverageIt")) {
                val execDir = layout.buildDirectory.dir("jacoco-it").get().asFile
                execDir.mkdirs()
                systemProperty("aeroncache.coverage.enabled", "true")
                systemProperty("aeroncache.coverage.agentJar",
                    rootProject.configurations["jacocoAgentRuntime"].singleFile.absolutePath)
                systemProperty("aeroncache.coverage.cliJar",
                    rootProject.configurations["jacocoCliRuntime"].singleFile.absolutePath)
                systemProperty("aeroncache.coverage.outputDir", execDir.absolutePath)
            }
        }
    }
}

// Production modules whose code runs inside the backend images; integration coverage is attributed
// to these (never to the test-only cache-integration modules).
val coverableBackendModules = listOf(
    ":cache-cluster",
    ":cache-common",
    ":cache-spi",
    ":cache-spi-impl:map-cache:map-cache-core",
    ":cache-messages-http",
    ":cache-http:http-server-jooby",
    ":cache-http:http-fanout",
    ":cache-http:http-clustertools",
    ":cache-ws:ws-server-jooby",
    ":cache-sse:sse-server-jooby"
)

// Exec source for the reports: a directory via -PcoverageExecDir (the CI fan-in points this at the
// exec dumped by every module, merged), otherwise each TestContainers module's own build/jacoco-it
// dumps. Each report maps the exec onto one backend module's classfiles and writes into that
// module's build/reports/jacoco-it, so coverage-summary.py (--reports-subdir jacoco-it) attributes
// it right. The default is enumerated per module (not a rootDir glob) so the report tasks do not
// pick up, and appear to depend on, every module's compiled output.
val integrationExecSource = if (project.hasProperty("coverageExecDir")) {
    files(fileTree(project.property("coverageExecDir").toString()) { include("**/*.exec") })
} else {
    val testContainersModules = subprojects.filter {
        it.path.startsWith(":cache-integration:clustered:") || it.path.startsWith(":cache-integration:ephemeral:")
    }
    files(testContainersModules.map { m ->
        fileTree(m.layout.buildDirectory.dir("jacoco-it")) { include("*.exec") }
    })
}

// Every production module that could carry coverage: has Java main sources and is not one of the
// test-only cache-integration modules. The "combined" scope spans all of these (unit everywhere,
// plus integration for the backend subset) so its repo-wide number isn't missing unit-only modules
// such as cache-client or the gateways.
val productionModules = subprojects
    .filter { it.file("src/main/java").isDirectory && !it.path.startsWith(":cache-integration") }
    .map { it.path }

// Registers one JaCoCo report per module, each mapping the chosen exec data onto that module's
// classfiles and writing XML + HTML under build/reports/<reportSubdir>, so that coverage-summary.py
// (--reports-subdir <reportSubdir>) attributes each report to the right module.
//
//   reportName         the umbrella task that depends on all per-module reports
//   reportSubdir       build/reports/<reportSubdir> (the dashboard scope folder)
//   modulePaths        the modules to report on
//   includeUnitExec    also merge each module's own unit test.exec
//   wantsIntegration   for a given module, whether to merge the container exec too
fun registerCoverageReports(
    reportName: String,
    reportSubdir: String,
    modulePaths: List<String>,
    includeUnitExec: Boolean,
    wantsIntegration: (String) -> Boolean,
) {
    val umbrella = tasks.register(reportName) {
        group = "verification"
        description = "Builds per-module $reportSubdir coverage reports"
    }
    modulePaths.forEach { modulePath ->
        val slug = modulePath.removePrefix(":").replace(":", "-")
        val target = project(modulePath)

        val reportTask = tasks.register<JacocoReport>("${reportName}_$slug") {
            group = "verification"
            description = "$reportSubdir coverage for $modulePath"
            dependsOn("$modulePath:classes")

            if (wantsIntegration(modulePath)) {
                executionData.from(integrationExecSource)
            }
            if (includeUnitExec) {
                // The module's unit coverage is the test task's own exec; depend on it so the exec
                // exists and the dependency on that output is declared.
                dependsOn("$modulePath:test")
                executionData.from(fileTree(target.layout.buildDirectory.dir("jacoco")) { include("*.exec") })
            }

            classDirectories.setFrom(target.layout.buildDirectory.dir("classes/java/main"))
            sourceDirectories.setFrom(target.file("src/main/java"))

            reports {
                xml.required.set(true)
                html.required.set(true)
                xml.outputLocation.set(target.layout.buildDirectory.file("reports/$reportSubdir/report.xml"))
                html.outputLocation.set(target.layout.buildDirectory.dir("reports/$reportSubdir/html"))
            }

            // Skip when there is no exec data at all (e.g. coverage was not collected).
            onlyIf { !executionData.isEmpty }
        }

        umbrella.configure { dependsOn(reportTask) }
    }
}

// Integration-only: container exec mapped onto the backend modules' classfiles.
registerCoverageReports(
    "integrationCoverageReport", "jacoco-it",
    modulePaths = coverableBackendModules, includeUnitExec = false, wantsIntegration = { true },
)
// Combined: every production module's unit exec, plus container exec for the backend subset.
registerCoverageReports(
    "combinedCoverageReport", "jacoco-combined",
    modulePaths = productionModules, includeUnitExec = true,
    wantsIntegration = { it in coverableBackendModules },
)

tasks.register("bumpVersion") {
    description = "Bumps the version in gradle.properties. Use -Ptype=[major|minor|patch] and -Psnapshot=[true|false]"
    group = "versioning"
    doLast {
        val type = project.findProperty("type") as? String ?: "patch"
        val isSnapshot = (project.findProperty("snapshot") as? String)?.toBoolean() ?: true
        
        val propsFile = file("gradle.properties")
        val content = propsFile.readText()
        val versionRegex = Regex("version=([0-9]+)\\.([0-9]+)\\.([0-9]+)(.*)")
        val match = versionRegex.find(content) ?: throw GradleException("Could not find version matching X.Y.Z in gradle.properties")
        
        val (major, minor, patch, oldSuffix) = match.destructured
        
         // If dropping snapshot, we usually don't increment the number if we're just finalizing the current snapshot
        val finalizeOnly = !isSnapshot && oldSuffix.contains("-SNAPSHOT") && type == "patch" && project.findProperty("type") == null
        
        var newMajor = major.toInt()
        var newMinor = minor.toInt()
        var newPatch = patch.toInt()
        var newSuffix = if (isSnapshot) "-SNAPSHOT" else ""

        if (!finalizeOnly) {
            when (type.lowercase()) {
                "major" -> { newMajor++; newMinor = 0; newPatch = 0 }
                "minor" -> { newMinor++; newPatch = 0 }
                "patch" -> newPatch++
                else -> throw GradleException("Unknown release type: $type. Use major, minor, or patch.")
            }
        }
        
        val newVersion = "$newMajor.$newMinor.$newPatch$newSuffix"
        val newContent = content.replace("version=${match.groupValues[1]}.${match.groupValues[2]}.${match.groupValues[3]}$oldSuffix", "version=$newVersion")
        propsFile.writeText(newContent)
        
        println("Bumped version: ${match.groupValues[1]}.${match.groupValues[2]}.${match.groupValues[3]}$oldSuffix -> $newVersion")
    }
}

tasks.register("release") {
    description = "Bumps version, commits, pushes, and creates a formal GitHub release to trigger CI publishing"
    group = "versioning"
    dependsOn("bumpVersion")
    
    doLast {
        val propsFile = file("gradle.properties")
        val content = propsFile.readText()
        val versionRegex = Regex("version=(.*)")
        val match = versionRegex.find(content) ?: throw GradleException("Could not find version in gradle.properties")
        val newVersion = match.groupValues[1].trim()
        val tagName = "v$newVersion"
        
        println("==> Staging gradle.properties...")
        ProcessBuilder("git", "add", "gradle.properties").redirectErrorStream(true).start().waitFor()
        
        println("==> Committing version bump to $newVersion...")
        ProcessBuilder("git", "commit", "-m", "Release $tagName").redirectErrorStream(true).start().waitFor()
        
        println("==> Pushing commit to GitHub...")
        ProcessBuilder("git", "push", "origin", "HEAD").redirectErrorStream(true).start().waitFor()
        
        println("==> Creating formal GitHub Release $tagName...")
        val ghProcess = ProcessBuilder("gh", "release", "create", tagName, "--generate-notes", "--title", "Release $tagName")
            .redirectErrorStream(true)
            .start()
        val ghOutput = ghProcess.inputStream.bufferedReader().readText()
        ghProcess.waitFor()
        if (ghProcess.exitValue() != 0) {
            println(ghOutput)
            throw GradleException("Failed to create GitHub release")
        }
        
        println("==> Successfully released $tagName! The GitHub action should now publish the packages.")
    }
}
