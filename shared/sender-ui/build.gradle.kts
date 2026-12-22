plugins {
    alias(libs.plugins.kmp)
    alias(libs.plugins.android.kmp)
    alias(libs.plugins.compose)
    alias(libs.plugins.compose.compiler)
}

kotlin {
    jvmToolchain(libs.versions.jdk.get().toInt())
    jvm()
    android {
        namespace = "io.github.zhaibingye.flowlight.sender.ui"
        compileSdk { version = release(37) { minorApiLevel = 2 } }
        buildToolsVersion = libs.versions.buildTools.get()
        compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
        minSdk = 26
    }
    sourceSets {
        commonMain.dependencies {
            implementation(project(":shared:core"))
            implementation(libs.compose.foundation)
            implementation(libs.compose.ui)
            implementation(libs.compose.runtime)
        }
    }
}
