import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

/** Where the release key is: "signing" in local.properties names a file with storeFile, storePassword, keyAlias and keyPassword. */
fun properties(file: File) = Properties().apply { if (file.exists()) file.inputStream().use(::load) }
val releaseKey = properties(rootProject.file("local.properties")).getProperty("signing")?.let(::File)

android {
    namespace = "app.ciderpane.android"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }
    defaultConfig {
        applicationId = "app.ciderpane"
        // Older versions have no low-latency decoding. NVIDIA's Shield has this one.
        minSdk = 30
        // 37 would ask for permission to reach Macs on this network.
        targetSdk = 36
        versionCode = 7
        versionName = "1.4.0"
        // No phone or TV with this Android has a 32-bit Intel processor.
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64") }
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    signingConfigs {
        if (releaseKey != null) create("release") {
            val key = properties(releaseKey)
            // A wrong path must stop the build, not sign with the test key.
            storeFile = releaseKey.resolveSibling(checkNotNull(key.getProperty("storeFile")) { "no key in $releaseKey" })
            storePassword = key.getProperty("storePassword")
            keyAlias = key.getProperty("keyAlias")
            keyPassword = key.getProperty("keyPassword")
        }
    }
    buildTypes {
        release {
            // Without a release key, this PC's own test key.
            signingConfig = signingConfigs.getByName(if (releaseKey != null) "release" else "debug")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    androidResources { localeFilters += "en" }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
    buildFeatures {
        compose = true
        aidl = true
        buildConfig = true
    }
    packaging { resources { excludes += "/META-INF/{AL2.0,LGPL2.1}" } }
    sourceSets["main"].assets.directories += rootProject.file("licenses/common").path
    sourceSets["androidTest"].resources.directories += rootProject.file("desktop/src/test/resources").path
}

dependencies {
    implementation(project(":core"))
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.compose)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.concentus)
    implementation(libs.conscrypt.android)
    testImplementation(libs.junit)
    androidTestImplementation(project(":ard-session", "testSupport"))
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
}

/** What [OldestAndroidTest] looks at: the shared modules, and which Android has what. */
val shared by configurations.creating { isTransitive = false }
dependencies { for (module in listOf(":ard", ":ard-session", ":link", ":core")) shared(project(module)) }
tasks.withType<Test>().configureEach {
    val jars = files(shared)
    val versions = androidComponents.sdkComponents.bootClasspath.map { it.first { jar -> jar.asFile.name == "android.jar" }.asFile.resolveSibling("data/api-versions.xml") }
    inputs.files(jars)
    doFirst {
        systemProperty("ciderpane.shared", jars.asPath)
        systemProperty("ciderpane.apiVersions", versions.get().path)
    }
}
