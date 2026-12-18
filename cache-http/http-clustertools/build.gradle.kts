plugins {
    application
    alias(libs.plugins.jib)
}

application {
    mainClass.set("com.bhf.aeroncache.clustertools.application.ClusterToolsHTTPApplication")
}

dependencies {
    implementation(libs.log4j.api)
    implementation(libs.log4j.core)
    implementation(libs.slf4j)
    implementation(libs.jackson.core)
    implementation(libs.micrometer.core)
    implementation(libs.micrometer.prometheus)
    implementation(libs.jooby.kotlin)
    implementation(libs.jooby.netty)
    implementation(libs.jooby.jackson)
    implementation(libs.aeron)
    implementation(project(":cache-common"))
    implementation(project(":cache-messages-http"))
    implementation(project(":cache-spi"))
    runtimeOnly(project(":cache-spi-impl:map-cache:map-cache-core"))

    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.test {
    useJUnitPlatform()
    jvmArgs("--add-opens", "java.base/jdk.internal.misc=ALL-UNNAMED")
    jvmArgs("--add-opens", "java.base/java.util.zip=ALL-UNNAMED")
}

apply(plugin = "com.google.cloud.tools.jib")

configure<com.google.cloud.tools.jib.gradle.JibExtension> {
    from {
        image = "docker://eclipse-temurin:25-jre"
    }
    to {
        val reg = project.findProperty("dockerRegistry")?.toString() ?: ""
        image = if (reg.isEmpty()) "aeroncache-http-clustertools" else "$reg/aeroncache-http-clustertools"
        tags = setOf(project.version.toString(), "latest")
    }
    container {
        mainClass = "com.bhf.aeroncache.clustertools.application.ClusterToolsHTTPApplication"
        jvmFlags = listOf(
            "--enable-preview",
            "--add-opens=java.base/jdk.internal.misc=ALL-UNNAMED",
        )
        // 7080 matches the clustertools liveness/readiness probes in aeroncache-cluster values.yaml
        ports = listOf("7080")
    }
}