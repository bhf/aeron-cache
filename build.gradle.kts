import org.gradle.testing.jacoco.plugins.JacocoPluginExtension
import org.gradle.testing.jacoco.tasks.JacocoReport

plugins{
    alias(libs.plugins.lombok)
    application
}

val appVersion = project.version.toString()
val dockerRegistry = project.findProperty("dockerRegistry")?.toString() ?: ""
val agronaVersion = libs.versions.agrona.get()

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
                dependsOn(":cache-http:http-server-javalin:jibDockerBuild")
                dependsOn(":cache-http:http-clustertools:jibDockerBuild")
                dependsOn(":cache-sse:sse-server-jooby:jibDockerBuild")
                dependsOn(":cache-ws:ws-server-javalin:jibDockerBuild")
                dependsOn(":cache-cluster:jibDockerBuild")
                dependsOn(":cache-monolith:jibDockerBuild")
            }
        }

        if (project.path.startsWith(":cache-integration:clustered:") ||
            project.path.startsWith(":cache-integration:ephemeral:") ||
            project.path.startsWith(":cache-integration:soak:") ||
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
            toolVersion = "0.8.15"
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
