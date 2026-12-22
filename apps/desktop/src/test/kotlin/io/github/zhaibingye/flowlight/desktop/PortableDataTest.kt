package io.github.zhaibingye.flowlight.desktop

import io.github.zhaibingye.flowlight.core.SenderPreferences
import io.github.zhaibingye.flowlight.transport.Device
import io.github.zhaibingye.flowlight.transport.Endpoint
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.Properties
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import kotlin.test.*

class PortableDataTest {
    private val build = Path.of("../../build/windows")
    private fun isolated(test: (Path, Path) -> Unit) {
        val root = Files.createTempDirectory(Files.createDirectories(build), "data-test-")
        try {
            val dir = Files.createDirectories(root.resolve("data/config"))
            test(root, dir.resolve("settings.properties"))
        } finally {
            Files.walk(root).use { paths ->
                paths.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
            }
        }
    }

    @Test fun oldSettingsKeepDefaultsAndUnknownKeysSurviveMultipleSaves() = isolated { root, file ->
        Files.writeString(file, "audio=false\nfuture.key=\\u6d41\\u5149\n")
        val settings = PortableSettings(root)
        assertFalse(settings.preferences.audio)
        assertTrue(settings.preferences.reconnect)
        assertEquals(Hotkeys(), settings.hotkeys())
        settings.write(settings.preferences.copy(stats = true), Hotkeys("F--Q"))
        settings.write(settings.preferences.copy(audio = true), settings.hotkeys())
        val current = PortableSettings(root)
        assertTrue(current.preferences.stats && current.preferences.audio)
        assertEquals(Hotkeys("F--Q"), current.hotkeys())
        val raw = Properties().apply { Files.newInputStream(file).use { load(it) } }
        assertEquals("流光", raw.getProperty("future.key"))
    }

    @Test fun malformedFlagsDoNotEnableAudioResumeOrHotkeys() = isolated { root, file ->
        Files.writeString(file, "audio=invalid\nreconnect=\nkeys=FFFF\nstats=true\n")
        val settings = PortableSettings(root)
        assertTrue(settings.preferences.stats)
        assertFalse(settings.preferences.audio)
        assertFalse(settings.preferences.reconnect)
        assertFalse(settings.hotkeys().enabled)
        assertTrue(settings.warning.isNotEmpty())
        settings.write(settings.preferences, settings.hotkeys())
        assertEquals("", PortableSettings(root).warning)
    }

    @Test fun malformedOrOversizedFilesAreLeftIntact() = isolated { root, file ->
        for (contents in listOf("audio=\\uX000", "", "x".repeat(65537))) {
            Files.writeString(file, contents)
            assertFailsWith<IOException> { PortableSettings(root) }
            assertEquals(contents, Files.readString(file))
            assertFalse(Files.exists(root.resolve("data/security")))
        }
    }

    @Test fun staleModelCannotOverwriteNewSettingsOrClaimSuccess() = isolated { root, file ->
        val old = PortableSettings(root)
        val model = DesktopModel(old, null, old.preferences, demo = true)
        val fresh = PortableSettings(root)
        fresh.write(fresh.preferences.copy(audio = false), Hotkeys())
        val before = Files.readAllBytes(file)
        assertFalse(model.persist(old.preferences.copy(stats = true), Hotkeys("F--Q")))
        assertEquals(old.preferences, model.preferences)
        assertEquals(Hotkeys(), model.keys)
        assertTrue(model.warning.contains("重新打开"))
        assertContentEquals(before, Files.readAllBytes(file))
    }

    @Test fun simultaneousFirstWritesHaveOneWinnerAndLeaveNoTemporaryFiles() = isolated { root, file ->
        val writers = List(4) { PortableSettings(root) }
        val start = CountDownLatch(1)
        Executors.newFixedThreadPool(writers.size).use { pool ->
            val attempts = writers.mapIndexed { i, settings ->
                pool.submit<Boolean> {
                    start.await()
                    try {
                        settings.write(settings.preferences, Hotkeys("ABCD".substring(i) + "-".repeat(i)))
                        true
                    } catch (_: IOException) { false }
                }
            }
            start.countDown()
            assertEquals(1, attempts.count { it.get() })
        }
        assertEquals(listOf(file), Files.list(file.parent).use { it.toList() })
    }

    @Test fun deletedSettingsAreNotSilentlyRecreatedByAnOldWindow() = isolated { root, file ->
        val prefs = PortableSettings(root)
        prefs.write(prefs.preferences, Hotkeys())
        Files.delete(file)
        assertFailsWith<PortableDataError> { prefs.write(prefs.preferences, Hotkeys()) }
        assertFalse(Files.exists(file))
        assertEquals(0L, Files.list(file.parent).use { it.count() })
    }

    @Test fun aBusyWriterLeavesTheLockAndSettingsAlone() = isolated { root, file ->
        val prefs = PortableSettings(root)
        val lock = file.resolveSibling("settings.properties.lock")
        Files.writeString(lock, "test")
        assertFailsWith<IOException> { prefs.write(prefs.preferences, Hotkeys()) }
        assertFalse(Files.exists(file))
        assertEquals("test", Files.readString(lock))
        Files.delete(lock)
        prefs.write(prefs.preferences, Hotkeys())
        assertTrue(Files.isRegularFile(file))
    }

    @Test fun aReplacedFileIsNotFollowedOrOverwritten() = isolated { root, file ->
        val prefs = PortableSettings(root)
        Files.createDirectory(file)
        assertFailsWith<IOException> { prefs.write(prefs.preferences, Hotkeys()) }
        assertTrue(Files.isDirectory(file))
        assertFailsWith<IOException> { PortableSettings(root) }
        assertEquals(listOf(file), Files.list(file.parent).use { it.toList() })
    }

    @Test fun staleIdentityIsReportedBeforeConnecting() = isolated { root, _ ->
        if (!System.getProperty("os.name").startsWith("Windows")) return@isolated
        WinNative.load(build)
        val vault = WindowsVault(root)
        val profile = root.resolve("data/security/identity.dpapi")
        Files.delete(profile)
        val progress = mutableListOf<Progress>()
        DesktopSession(Source(1, 0, 0, 640, 360, "Demo"), SenderPreferences(), vault,
            Endpoint("192.168.1.2", 5000)) { progress.add(it) }.run()
        assertTrue(progress.single().text.contains("重新打开"))
        assertFalse(Files.exists(profile))
    }

    @Test fun staleVaultCannotRestoreForgottenDevice() = isolated { root, _ ->
        if (!System.getProperty("os.name").startsWith("Windows")) return@isolated
        WinNative.load(build)
        val first = WindowsVault(root)
        val device = Device("0".repeat(64), "SyntheticProjector")
        first.save(device)
        val stale = WindowsVault(root)
        first.remove(device.fingerprint)
        assertFailsWith<IOException> { stale.save(device) }
        assertTrue(WindowsVault(root).list().isEmpty())
    }
}
