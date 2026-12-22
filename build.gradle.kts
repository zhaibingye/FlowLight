plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.android.kmp) apply false
    alias(libs.plugins.kmp) apply false
    alias(libs.plugins.jvm) apply false
    alias(libs.plugins.compose) apply false
    alias(libs.plugins.compose.compiler) apply false
}

// Only ship the QR codec. The unrelated PDF417 tables are particularly costly for D8.
val qrLibrary = configurations.create("qrLibrary") { isTransitive = false }
dependencies { qrLibrary(libs.zxing) }
tasks.register<Jar>("qrCodeJar") {
    archiveFileName.set("zxing-qr.jar")
    destinationDirectory.set(layout.buildDirectory.dir("qr"))
    from(provider { zipTree(qrLibrary.singleFile) }) {
        include("com/google/zxing/*.class", "com/google/zxing/common/**", "com/google/zxing/qrcode/**",
            "META-INF/LICENSE*", "META-INF/NOTICE*")
        exclude("com/google/zxing/MultiFormat*")
    }
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
}

// Record the selected runtime graph, including transitive modules and the filtered QR input.
// File dependencies and the runtime supplied by jpackage are checked separately at packaging time.
val runtimeGraphs = mapOf(
    "android-receiver" to listOf("benchmarkRuntimeClasspath", "liteRuntimeClasspath", "liteReleaseRuntimeClasspath", "releaseRuntimeClasspath"),
    "android-sender" to listOf("debugRuntimeClasspath", "releaseRuntimeClasspath"),
    "desktop" to listOf("runtimeClasspath"),
)
val inventory = tasks.register("runtimeInventory") { group = "verification" }
val verifyInventory = tasks.register("verifyRuntimeInventory") {
    group = "verification"
    dependsOn(inventory)
    doLast {
        runtimeGraphs.forEach { (app, names) ->
            val expected = file("distribution/$app/licenses/modules.txt").readLines()
            names.forEach { name ->
                val actual = layout.buildDirectory.file("inventory/$app/$name.txt").get().asFile.readLines()
                check(expected == actual) {
                    "Review licenses for $app/$name. Added: ${actual - expected}. Removed: ${expected - actual}."
                }
                if (app == "android-receiver") {
                    check(actual.none { it.startsWith("androidx.compose") || it.startsWith("org.jetbrains.compose") ||
                        it.startsWith("androidx.camera") || it.startsWith("org.jetbrains.skiko") })
                }
            }
        }
        check(file("LICENSE").readLines() == file("distribution/common/licenses/GPL-3.0.txt").readLines())
    }
}
runtimeGraphs.forEach { (app, names) ->
    val module = project(":apps:$app")
    val snapshot = module.tasks.register("runtimeInventory") {
        group = "verification"
        val output = rootProject.layout.buildDirectory.dir("inventory/$app")
        doLast {
            val dir = output.get().asFile.apply { mkdirs() }
            names.forEach { name ->
                val graphs = listOf(module.configurations.getByName(name)) +
                    if (app == "desktop") emptyList() else listOf(qrLibrary)
                val versions = graphs.flatMap { graph ->
                    val result = graph.incoming.resolutionResult
                    val missing = result.allDependencies.filterIsInstance<UnresolvedDependencyResult>()
                    check(missing.isEmpty()) { "Unresolved modules in $app/$name: $missing" }
                    result.allComponents.mapNotNull { it.id as? ModuleComponentIdentifier }
                }.map { "${it.group}:${it.module}:${it.version}" }.toSortedSet()
                check(versions.isNotEmpty())
                dir.resolve("$name.txt").writeText(versions.joinToString("\n", postfix = "\n"))
            }
        }
    }
    inventory.configure { dependsOn(snapshot) }
}
