plugins {
    alias(libs.plugins.kotlin.jvm)
    application
}

kotlin { jvmToolchain(21) }

application {
    mainClass = "dev.sebastiano.geppetto.session.ArdctlKt"
    applicationName = "ardctl"
}

dependencies {
    api(project(":ard"))
    api(libs.kotlinx.coroutines.core)
    testImplementation(libs.junit)
    testImplementation(kotlin("test-junit"))
    testImplementation(libs.kotlinx.coroutines.test)
}

// These suites wait on real timers and sockets, so they gain from running side by side.
tasks.test { maxParallelForks = 3 }

val testSupport: Configuration by configurations.creating
val testSupportJar by tasks.registering(Jar::class) {
    archiveClassifier = "test-support"
    from(sourceSets.test.get().output)
    include("dev/sebastiano/geppetto/session/testing/**")
}
artifacts { add(testSupport.name, testSupportJar) }
