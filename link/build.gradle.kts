plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

kotlin { jvmToolchain(21) }

dependencies {
    api(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.serialization.json)
    // Each app brings its own, with the native part for where it runs.
    compileOnly(variantOf(libs.conscrypt.openjdk) { classifier("windows-x86_64") })
    testImplementation(variantOf(libs.conscrypt.openjdk) { classifier("windows-x86_64") })
    testImplementation(libs.junit)
    testImplementation(kotlin("test-junit"))
}

tasks.test {
    systemProperty("vectors", rootProject.file("protocol/vectors").path)
    systemProperty("org.conscrypt.native.workdir", layout.buildDirectory.dir("native").get().asFile.path)
}
