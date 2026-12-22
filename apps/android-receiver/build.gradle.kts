plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "io.github.zhaibingye.flowlight.receiver"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    buildToolsVersion = libs.versions.buildTools.get()
    defaultConfig {
        minSdk = 24
        applicationId = "io.github.zhaibingye.flowlight.receiver"
        targetSdk = 37
        versionCode = libs.versions.appCode.get().toInt()
        versionName = libs.versions.app.get()
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { buildConfig = true }
    sourceSets.getByName("main").assets.directories.addAll(listOf(
        rootProject.file("distribution/common").path, rootProject.file("distribution/android-receiver").path))
    androidResources { noCompress += "mp4" }
    packaging.jniLibs.useLegacyPackaging = true
    // Opt in for the distribution build. Normal development still produces a single APK.
    splits.abi {
        isEnable = providers.gradleProperty("flowlight.abiSplits").orNull == "true"
        reset()
        include("armeabi-v7a", "arm64-v8a", "x86", "x86_64")
        isUniversalApk = true
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
        // Installable size/performance build. Never use the development key for a release.
        create("benchmark") {
            initWith(getByName("release"))
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += "release"
            versionNameSuffix = "-test"
        }
        create("liteRelease") {
            initWith(getByName("release"))
            matchingFallbacks += "release"
            versionNameSuffix = "-lite"
        }
        create("lite") {
            initWith(getByName("benchmark"))
            versionNameSuffix = "-lite"
            matchingFallbacks += "release"
        }
    }
    listOf("release", "benchmark", "debug").forEach {
        sourceSets.getByName(it).jniLibs.directories.add(rootProject.file("platform/ffmpeg/generated/jniLibs").path)
        sourceSets.getByName(it).assets.directories.add(rootProject.file("platform/ffmpeg/generated/assets").path)
        sourceSets.getByName(it).assets.directories.add(rootProject.file("platform/ffmpeg/notices").path)
    }
}

// Neither Lite build ships native libraries.
androidComponents.onVariants { variant ->
    if (variant.buildType == "lite" || variant.buildType == "liteRelease") {
        variant.outputs.filter { it.filters.isNotEmpty() }.forEach { it.enabled.set(false) }
    }
}

dependencies {
    implementation(files(rootProject.tasks.named("qrCodeJar")))
    implementation(project(":shared:transport"))
    implementation(project(":shared:core"))
    implementation(project(":platform:android-media"))
}
