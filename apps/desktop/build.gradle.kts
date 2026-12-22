import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import org.jetbrains.compose.desktop.application.tasks.AbstractJPackageTask

plugins {
    alias(libs.plugins.jvm)
    alias(libs.plugins.compose)
    alias(libs.plugins.compose.compiler)
}

// Keep jpackage argument files and native launcher paths independent of the Windows code page.
if (System.getProperty("os.name").startsWith("Windows") && projectDir.path.any { it.code > 127 }) {
    val instance = rootDir.absolutePath.hashCode().toUInt().toString(16)
    val staging = gradle.gradleUserHomeDir.resolve("caches/flowlight/$instance/desktop")
    require(staging.path.all { it.code < 128 }) { "请设置纯 ASCII 路径的 GRADLE_USER_HOME 以便打包。" }
    layout.buildDirectory.set(staging)
}

val jdk = libs.versions.jdk.get().toInt()
val appVersion = libs.versions.app.get()
kotlin { jvmToolchain(jdk) }

dependencies {
    implementation(project(":shared:core"))
    implementation(project(":shared:sender-ui"))
    implementation(libs.compose.runtime)
    implementation(libs.compose.foundation)
    implementation(libs.compose.ui)
    implementation(project(":shared:transport"))
    implementation(libs.bcpkix)
    testImplementation(kotlin("test"))
}

compose.desktop {
    application {
        mainClass = "io.github.zhaibingye.flowlight.desktop.MainKt"
        nativeDistributions {
            packageName = "FlowLight"
            packageVersion = appVersion.substringBefore('-')
            modules("jdk.unsupported", "java.management", "jdk.crypto.ec", "java.naming")
        }
    }
}

// Compose 1.13 always prepends this tool directory to PATH on Windows.
// A portable app-image uses only the JDK's jpackage, so do not download WiX.
tasks.withType<AbstractJPackageTask>().configureEach {
    if (targetFormat == TargetFormat.AppImage && System.getProperty("os.name").startsWith("Windows")) {
        wixToolsetDir.set(file(System.getProperty("java.home")).resolve("bin"))
    }
}

val windowsApp = layout.buildDirectory.dir("compose/binaries/main/app/FlowLight")
val portable = rootProject.layout.buildDirectory.dir("portable/FlowLight")
val nativeDir = rootProject.layout.buildDirectory.dir("windows")
val nativeBuild = tasks.register<Exec>("buildWindowsBridge") {
    workingDir(rootProject.projectDir)
    inputs.files(rootProject.fileTree("platform/windows-media") { exclude("tests/**") },
        rootProject.file("tools/build-windows.cmd"), rootProject.file("tools/windows-env.cmd"))
    outputs.files(nativeDir.map { it.file("FlowLight.exe") }, nativeDir.map { it.file("flowlight.dll") })
    inputs.property("jdkVersion", System.getProperty("java.runtime.version"))
    environment("JAVA_HOME", System.getProperty("java.home"))
    commandLine("cmd.exe", "/d", "/c", "tools\\build-windows.cmd")
}

tasks.register<Sync>("preparePortable") {
    inputs.property("applicationVersion", appVersion)
    group = "distribution"
    description = "Prepare a Windows x64 development image, including the local JVM and Skiko."
    dependsOn("createDistributable", nativeBuild)
    from(windowsApp) { into("bin") }
    from(nativeDir) { include("FlowLight.exe", "flowlight.dll") }
    from(rootProject.file("LICENSE"))
    from(rootProject.file("distribution/common")) { exclude("licenses/GPL-3.0.txt") }
    from(rootProject.file("distribution/desktop"))
    // Compose already unpacks Skiko alongside the jars and sets skiko.library.path.
    preserve { include("data/**") }
    into(portable)
    doLast {
        val root = portable.get().asFile
        listOf("config", "logs", "cache", "temp").forEach { root.resolve("data/$it").mkdirs() }
        val config = root.resolve("bin/app/FlowLight.cfg")
        val options = listOf(
            "--enable-native-access=ALL-UNNAMED",
            "-Dflowlight.version=$appVersion",
            "-Duser.home=\$APPDIR/../../data",
            "-Djava.io.tmpdir=\$APPDIR/../../data/temp",
            "-Dskiko.data.path=\$APPDIR/../../data/cache",
            "-XX:ErrorFile=\$APPDIR/../../data/logs/hs_err_pid%p.log",
            "-XX:-UsePerfData"
        ).joinToString("\n") { "java-options=$it" }
        val template = windowsApp.get().file("app/FlowLight.cfg").asFile.readText()
        check("[JavaOptions]" in template)
        config.writeText(template.replace("[JavaOptions]", "[JavaOptions]\n$options"))
    }
}

tasks.test {
    jvmArgs("--enable-native-access=ALL-UNNAMED")
    reports.junitXml.outputLocation.set(rootProject.layout.buildDirectory.dir("verification/desktop"))
    if (System.getProperty("os.name").startsWith("Windows")) dependsOn(nativeBuild)
}

tasks.register("prepareAndroidProbe") {
    dependsOn("testClasses", "preparePortable")
    val testClasses = sourceSets.test.get().output.classesDirs
    val probe = rootProject.layout.buildDirectory.file("windows/probe-classpath.txt")
    doLast { probe.get().asFile.writeText(testClasses.asPath) }
}

tasks.register<Zip>("portableZip") {
    group = "distribution"
    dependsOn("preparePortable")
    // Only Build-Distribution may put a verified image next to its published checksums.
    destinationDirectory.set(rootProject.layout.buildDirectory.dir("distribution/windows"))
    archiveFileName.set("FlowLight-Windows-x64-$appVersion-local.zip")
    from(portable) {
        into("FlowLight")
        include("bin/**", "FlowLight.exe", "flowlight.dll", "LICENSE", "licenses/**")
    }
}
