plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

kotlin { jvmToolchain(21) }

dependencies {
    api(project(":ard-session"))
    api(project(":link"))
    api(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.zxing)
    testRuntimeOnly(variantOf(libs.conscrypt.openjdk) { classifier("windows-x86_64") })
    testImplementation(libs.junit)
    testImplementation(kotlin("test-junit"))
}

tasks.test { systemProperty("org.conscrypt.native.workdir", layout.buildDirectory.dir("native").get().asFile.path) }
