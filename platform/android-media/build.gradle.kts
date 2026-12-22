plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "io.github.zhaibingye.flowlight.media"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    buildToolsVersion = libs.versions.buildTools.get()
    defaultConfig {
        minSdk = 24
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    compileOnly(libs.android.annotation)
    implementation(project(":shared:transport"))
    implementation(project(":shared:core"))
}
