plugins {
    alias(libs.plugins.kmp)
    alias(libs.plugins.android.kmp)
}

kotlin {
    jvmToolchain(libs.versions.jdk.get().toInt())
    jvm()
    android {
        namespace = "io.github.zhaibingye.flowlight.transport"
        compileSdk { version = release(37) { minorApiLevel = 2 } }
        buildToolsVersion = libs.versions.buildTools.get()
        compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
        minSdk = 24
    }
    sourceSets {
        // SSLSocket and Bouncy Castle are shared by Android and the desktop JVM.
        listOf(jvmMain.get(), androidMain.get()).forEach { target ->
            target.kotlin.srcDir("src/jvmAndroid/kotlin")
            target.dependencies {
                api(project(":shared:core"))
                implementation(libs.bcprov)
                implementation(libs.gson)
            }
        }
        jvmTest.dependencies {
            implementation(kotlin("test"))
            implementation(libs.bcpkix)
        }
    }
}

tasks.register<JavaExec>("bandwidthProbe") {
    group = "verification"
    description = "Run a three-minute paced TCP loopback outside the regular test suite."
    dependsOn("jvmTestClasses")
    classpath = tasks.named<Test>("jvmTest").get().classpath
    mainClass.set("io.github.zhaibingye.flowlight.transport.BandwidthProbe")
}
