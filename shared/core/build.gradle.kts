plugins {
    alias(libs.plugins.kmp)
    alias(libs.plugins.android.kmp)
}

kotlin {
    jvmToolchain(libs.versions.jdk.get().toInt())
    jvm()
    android {
        namespace = "io.github.zhaibingye.flowlight.core"
        compileSdk { version = release(37) { minorApiLevel = 2 } }
        buildToolsVersion = libs.versions.buildTools.get()
        compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
        minSdk = 24
        withHostTest { }
    }
    sourceSets {
        commonTest.dependencies { implementation(kotlin("test")) }
    }
}
