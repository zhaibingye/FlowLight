plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.compose.compiler)
}

android {
    namespace = "io.github.zhaibingye.flowlight.sender"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    buildToolsVersion = libs.versions.buildTools.get()
    defaultConfig {
        minSdk = 26
        applicationId = "io.github.zhaibingye.flowlight.sender"
        targetSdk = 37
        versionCode = libs.versions.appCode.get().toInt()
        versionName = libs.versions.app.get()
    }
    buildFeatures { buildConfig = true }
    sourceSets.getByName("main").assets.directories.addAll(listOf(
        rootProject.file("distribution/common").path, rootProject.file("distribution/android-sender").path))
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(files(rootProject.tasks.named("qrCodeJar")))
    implementation(project(":shared:transport"))
    implementation(project(":platform:android-media"))
    implementation(project(":shared:core"))
    implementation(project(":shared:sender-ui"))
    implementation(libs.activity.compose)
    implementation(libs.android.ktx)
    implementation(libs.compose.runtime)
    implementation(libs.compose.foundation)
}
