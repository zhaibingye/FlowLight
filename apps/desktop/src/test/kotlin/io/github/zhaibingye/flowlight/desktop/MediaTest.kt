package io.github.zhaibingye.flowlight.desktop

import io.github.zhaibingye.flowlight.core.*
import io.github.zhaibingye.flowlight.sender.ui.CastStage
import io.github.zhaibingye.flowlight.sender.ui.ConnectionForm
import kotlin.test.*

class MediaTest {
    @Test fun backOnlyLeavesAnAddressOrCancelsAnActivePinPrompt() {
        val form = ConnectionForm()
        var cancellations = 0
        fun back(stage: CastStage) = form.back(stage) { cancellations++ }
        assertFalse(back(CastStage.Idle))
        form.showManual()
        assertTrue(back(CastStage.Idle))
        assertFalse(form.manual)
        assertTrue(back(CastStage.Pin))
        assertFalse(back(CastStage.Live))
        assertFalse(back(CastStage.Reconnecting))
        assertEquals(1, cancellations)
    }

    @OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
    @Test fun compactWindowAndManualAddressRenderInBothThemes() {
        if (!System.getProperty("os.name").startsWith("Windows")) return
        val dir = java.nio.file.Files.createDirectories(java.nio.file.Path.of("../../build/windows/ui-check"))
        for (mode in listOf(Appearance.LIGHT, Appearance.DARK)) {
            val model = DesktopModel(null, null, SenderPreferences(appearance = mode), demo = true)
            model.source = model.source?.copy(name = "流光合成窗口".repeat(16))
            val scene = androidx.compose.ui.ImageComposeScene(360, 640) { DesktopScreen(model) }
            try {
                for (view in listOf("home", "address")) {
                    if (view == "address") model.form.showManual()
                    scene.render().use { image ->
                        checkNotNull(image.encodeToData()).use { png ->
                            java.nio.file.Files.write(dir.resolve("$mode-$view.png"), png.bytes)
                        }
                    }
                }
            } finally { scene.close() }
        }
    }

    @OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
    @Test fun smallSenderShowsTheSelectedDeviceAcrossPairingAndRecovery() {
        if (!System.getProperty("os.name").startsWith("Windows")) return
        val dir = java.nio.file.Files.createDirectories(java.nio.file.Path.of("../../build/windows/ui-check"))
        for (mode in listOf(Appearance.LIGHT, Appearance.DARK)) {
            for (stage in listOf(CastStage.Pin, CastStage.Reconnecting, CastStage.Live)) {
                val view = io.github.zhaibingye.flowlight.sender.ui.Casting(stage, when (stage) {
                    CastStage.Live -> "画面已隐藏 · 声音已暂停"
                    CastStage.Reconnecting -> "保持暂停，正在重新连接…"
                    else -> ""
                }, { _, _, _ -> }, { _, _ -> }, {}, emptyList(), emptyList(), false, {}, {}, {},
                    save = { _, _ -> }, destination = "192.168.100.100:54682")
                val scene = androidx.compose.ui.ImageComposeScene(360, 640) {
                    io.github.zhaibingye.flowlight.sender.ui.FlowTheme(mode) {
                        io.github.zhaibingye.flowlight.sender.ui.SenderScreen(SenderPreferences(), false, view,
                            controls = {
                                io.github.zhaibingye.flowlight.sender.ui.ProtectionButtons(
                                    io.github.zhaibingye.flowlight.sender.ui.Protection.HIDDEN) {}
                            }, onChange = {})
                    }
                }
                try {
                    scene.render().use { image ->
                        checkNotNull(image.encodeToData()).use { png ->
                            java.nio.file.Files.write(dir.resolve("$mode-$stage.png"), png.bytes)
                        }
                    }
                } finally { scene.close() }
            }
        }
    }

    @Test fun aacUsesSampleTimeDespitePollingJitterAndRounding() {
        val clock = AudioPacketClock()
        val start = 10_000L
        val playback = io.github.zhaibingye.flowlight.transport.PlaybackClock()
        // Eight hours of synthetic timestamps compressed into a tight loop.
        val count = 8 * 3600 * 48000 / 1024
        for (i in 0..count) {
            val expected = start + i * 1_024_000_000L / 48_000
            val jitter = if (i % 3 == 1) 21_333 else 0
            val actual = clock.next(expected + 21_333 + jitter)
            if (actual != expected) fail("AAC packet $i drifted by ${actual - expected} us")
            if (i >= 5 && i % 3 == 0) {
                // Model a 5-packet PCM queue on a different monotonic clock.
                val written = (i + 1L) * 1024
                val played = written - 5 * 1024
                val now = 90_000_000L + played * 1_000_000 / 48_000
                playback.audio(actual + 21_333, written, played.toInt(), now)
                val videoPts = start + played * 1_000_000 / 48_000 + 20_000
                val delay = playback.video(videoPts, now, true)
                if (delay !in 19_999L..20_001L) fail("Unexpected delay at $i: $delay us")
            }
        }
    }

    @Test fun aacRestartsAfterSilenceAndNeverRewindsOnMuteOrBursts() {
        val clock = AudioPacketClock()
        assertEquals(0L, clock.next(1000))
        assertEquals(1_000_000L, clock.next(1_021_333))
        var last = 1_000_000L
        repeat(8) {
            val current = clock.next(1_021_333)
            assertTrue(current > last)
            last = current
        }
        clock.restart()
        assertTrue(clock.next(1_022_333) > last)
        clock.restart()
        assertEquals(2_000_000L, clock.next(2_021_333))
    }

    @Test fun highRateRequiresSustainedCaptureOrEncoderPressureToFallBack() {
        val load = CaptureLoad(120)
        var now = 0L
        var drops = 0L
        fun window(pollMs: Long, rejected: Int = 0): Boolean {
            drops += rejected
            var busy = false
            repeat(50) {
                now += 20_000_000
                busy = load.sample(now - pollMs * 1_000_000, now) { drops } || busy
            }
            return busy
        }
        load.sample(0, 0) { 0L }
        repeat(4) { assertFalse(window(1)) }
        repeat(2) { assertFalse(window(16)) }
        assertFalse(window(1))
        repeat(2) { assertFalse(window(1, 30)) }
        assertTrue(window(1, 30))
        assertFalse(window(1))
        repeat(2) { assertFalse(window(12)) }
        assertTrue(window(12))
    }

    @Test fun sizesStayInsideTheSdrEnvelope() {
        for ((w,h) in listOf(320 to 240, 3840 to 2160, 1081 to 2401, 6000 to 300)) {
            for (quality in Quality.entries) {
                val spec = Source(0,0,0,w,h,"").modes(quality, io.github.zhaibingye.flowlight.transport.DisplayCaps.legacy).first()
                assertTrue(spec.width <= w && spec.height <= h)
                assertTrue(spec.width % 2 == 0 && spec.height % 2 == 0)
            }
        }
    }
    @Test fun configBeforeIdrNeverEmitsInitialDeltaFrames() {
        val sent = mutableListOf<Pair<ByteArray, Int>>()
        val avc = VideoPackets(false) { data, flags -> sent += data to flags }
        avc.accept(byteArrayOf(0,0,1,0x41,11))
        avc.accept(byteArrayOf(0,0,1,0x67,42,0,0,0,1,0x68,43))
        assertTrue(sent.isEmpty())
        avc.accept(byteArrayOf(0,0,1,0x65,4,0,0,3,1))
        avc.accept(byteArrayOf(0,0,0,1,0x41,5))
        assertEquals(listOf(MediaHeader.CONFIG, MediaHeader.KEYFRAME, 0), sent.map { it.second })
        assertContentEquals(byteArrayOf(0,0,0,1,0x67,42,0,0,0,1,0x68,43), sent.first().first)
        assertContentEquals(byteArrayOf(0,0,0,1,0x65,4,0,0,3,1), sent[1].first)
    }
    @Test fun shortcutKeysCannotCollide() {
        assertFails { Hotkeys("FFMQ") }
        assertFails { Hotkeys("F+MQ") }
        assertEquals("F--Q", Hotkeys("F--Q").keys)
    }

    @Test fun nativeMediaAndDpapi() {
        if (!System.getProperty("os.name").startsWith("Windows")) return
        WinNative.load(java.nio.file.Path.of("../../build/windows"))
        checkEncoders()
        val root = kotlin.io.path.createTempDirectory(java.nio.file.Path.of("../../build/windows"), "vault-test")
        val file = root.resolve("data/security/identity.dpapi")
        try {
            val first = WindowsVault(root)
            val device = io.github.zhaibingye.flowlight.transport.Device("0".repeat(64), "SyntheticProjector")
            first.save(device)
            val second = WindowsVault(root)
            assertEquals(first.identity.certificate, second.identity.certificate)
            assertEquals(device.name, second.list().single().name)
            val custom = DevicePreferences(quality = Quality.P480, stats = true)
            second.setPreferences(device.fingerprint, custom)
            assertEquals(custom, WindowsVault(root).list().single().preferences)
            assertFalse(java.nio.file.Files.readAllBytes(file).decodeToString().contains(device.name))
            second.remove(device.fingerprint)
            assertTrue(WindowsVault(root).list().isEmpty())
            java.nio.file.Files.write(file, ByteArray(16))
            assertFails { WindowsVault(root) }
        } finally {
            // Windows can keep a just-deleted entry pending for a short time.
            for (entry in listOf(file, file.parent, file.parent.parent, root)) {
                for (attempt in 0..10) {
                    try {
                        java.nio.file.Files.deleteIfExists(entry)
                        break
                    } catch (e: java.nio.file.FileSystemException) {
                        if (attempt == 10) throw e
                        Thread.sleep(50)
                    }
                }
            }
        }
    }
}
