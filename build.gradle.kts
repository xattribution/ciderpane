plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.compose.multiplatform) apply false
}

// Windows tools still fail on very long paths. Set CIDERPANE_BUILD_DIR to build somewhere short.
System.getenv("CIDERPANE_BUILD_DIR")?.let { root ->
    allprojects { layout.buildDirectory.set(file("$root/${if (path == ":") "root" else name}")) }
}
