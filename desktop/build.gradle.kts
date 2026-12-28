import java.io.RandomAccessFile

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.compose.multiplatform)
}

kotlin {
    jvmToolchain(21)
    compilerOptions.optIn.addAll("androidx.compose.foundation.ExperimentalFoundationApi", "androidx.compose.ui.text.ExperimentalTextApi", "androidx.compose.ui.ExperimentalComposeUiApi")
}

val windows = "windows-x86_64"

dependencies {
    implementation(project(":core"))
    implementation(compose.desktop.windows_x64)
    implementation(libs.kotlinx.coroutines.swing)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.jna)
    implementation(libs.jna.platform)
    implementation(libs.ffmpeg)
    implementation(libs.javacpp)
    runtimeOnly(variantOf(libs.conscrypt.openjdk) { classifier(windows) })
    runtimeOnly(variantOf(libs.ffmpeg) { classifier(windows) })
    runtimeOnly(variantOf(libs.javacpp) { classifier(windows) })
    testImplementation(project(":ard-session", "testSupport"))
    testImplementation(libs.junit)
    testImplementation(kotlin("test-junit"))
}

compose.desktop {
    application {
        mainClass = "app.ciderpane.desktop.MainKt"
        // This collector pauses for under a millisecond, so it never costs a picture.
        // The soft limit makes it collect early instead of filling the whole gigabyte, which is there for a large clipboard.
        jvmArgs("-XX:+UseZGC", "-XX:+ZGenerational", "-Xms32m", "-Xmx1g", "-XX:SoftMaxHeapSize=128m")
        nativeDistributions {
            packageName = "Ciderpane"
            packageVersion = "1.4.0"
            description = "Ciderpane"
            modules("java.naming", "jdk.unsupported", "jdk.crypto.ec", "jdk.net")
            appResourcesRootDir = rootProject.layout.projectDirectory.dir("licenses")
            windows {
                iconFile = project.file("icons/ciderpane.ico")
            }
        }
        // Names are looked up from native code and by reflection, and the size saved is small.
        buildTypes.release.proguard.isEnabled = false
    }
}

tasks.test {
    maxParallelForks = 2
    systemProperty("org.conscrypt.native.workdir", layout.buildDirectory.dir("native").get().asFile.path)
    systemProperty("screens", layout.buildDirectory.dir("screens").get().asFile.path)
    testLogging {
        showStandardStreams = true
        events("failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}

// The real window against a pretend Mac: gradlew :desktop:demo
tasks.register<JavaExec>("demo") {
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass = "app.ciderpane.desktop.DemoKt"
}

// A pretend Mac for the Android app in an emulator: gradlew :desktop:phoneMac
tasks.register<JavaExec>("phoneMac") {
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass = "app.ciderpane.desktop.PhoneMacKt"
}

/** Whether a 64-bit Windows program has a signature in it. */
fun isSigned(file: File): Boolean = RandomAccessFile(file, "r").use { program ->
    fun number(at: Long): Int { program.seek(at); return Integer.reverseBytes(program.readInt()) }
    val header = number(0x3c).toLong()
    number(header + 24 + 112 + 4 * 8 + 4) != 0
}

// Builds the Windows app and signs what in it has no signature yet: SIGN=path/to/signer.sh gradlew :desktop:signedApp
tasks.register("signedApp") {
    dependsOn("createDistributable")
    val app = layout.buildDirectory.dir("compose/binaries/main/app/Ciderpane").get().asFile
    val signer = System.getenv("SIGN")
    doLast {
        requireNotNull(signer) { "Set SIGN to the script that signs files." }
        val files = app.walk().filter { it.extension in listOf("exe", "dll") && !isSigned(it) }.onEach { it.setWritable(true) }.toList()
        // Plain "bash" can be the one in WSL.
        val result = ProcessBuilder(listOf("C:/Program Files/Git/bin/bash.exe", signer.replace('\\', '/')) + files.map { it.path.replace('\\', '/') })
            .apply { environment()["SIGN_NAME"] = "Ciderpane" }.inheritIO().start().waitFor()
        check(result == 0) { "The signer failed with $result." }
        println("signed ${files.size} files")
    }
}

// An installer for the Windows app, signed when SIGN is set as for signedApp: gradlew :desktop:installer
tasks.register("installer") {
    val signer = System.getenv("SIGN")
    dependsOn(if (signer != null) "signedApp" else "createDistributable")
    val app = layout.buildDirectory.dir("compose/binaries/main/app/Ciderpane").get().asFile
    val out = layout.buildDirectory.dir("installer").get().asFile
    val script = file("setup.nsi")
    val version = compose.desktop.application.nativeDistributions.packageVersion!!
    // Another name makes a separate copy, to try the installer without touching the real app.
    val name = providers.gradleProperty("installName").getOrElse("Ciderpane")
    val nsis = System.getenv("MAKENSIS") ?: "C:/Program Files (x86)/NSIS/makensis.exe"
    val bash = "C:/Program Files/Git/bin/bash.exe"
    doLast {
        fun run(vararg command: String) {
            val result = ProcessBuilder(*command).apply { environment()["SIGN_NAME"] = "Ciderpane" }.inheritIO().start().waitFor()
            check(result == 0) { "${command.first()} failed with $result." }
        }
        out.mkdirs()
        val setup = out.resolve("$name-Setup.exe")
        val options = mutableListOf("-V2", "-WX", "-DNAME=$name", "-DVERSION=$version", "-DAPP=$app", "-DOUT=$setup")
        // NSIS makes the uninstaller itself, and hands it to this to be signed.
        val hand = out.resolve("sign.cmd")
        if (signer != null) {
            hand.writeText("@\"$bash\" \"${signer.replace('\\', '/')}\" \"%~1\"\r\n@exit /b %ERRORLEVEL%\r\n")
            options += "-DSIGNER=$hand"
        }
        run(nsis, *options.toTypedArray(), script.path)
        hand.delete()
        if (signer != null) run(bash, signer.replace('\\', '/'), setup.path.replace('\\', '/'))
        println("made $setup")
    }
}
