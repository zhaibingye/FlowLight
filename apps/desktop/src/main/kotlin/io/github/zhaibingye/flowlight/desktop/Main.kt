package io.github.zhaibingye.flowlight.desktop

import androidx.compose.runtime.*
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.unit.dp
import androidx.compose.ui.input.key.*
import androidx.compose.ui.window.*
import io.github.zhaibingye.flowlight.core.SenderPreferences
import io.github.zhaibingye.flowlight.core.Appearance
import io.github.zhaibingye.flowlight.core.Encoding
import io.github.zhaibingye.flowlight.sender.ui.*
import io.github.zhaibingye.flowlight.transport.discoveryLinks
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.nio.file.Files
import java.nio.file.Path
import javax.swing.JOptionPane

private object FlowIcon : Painter() {
    override val intrinsicSize = androidx.compose.ui.geometry.Size(64f, 64f)
    override fun DrawScope.onDraw() = drawFlowMark()
}

fun main(args: Array<String>) {
    val root = System.getProperty("jpackage.app-path")?.let { Path.of(it).parent.parent }
        ?: Path.of("..", "..", "build", "portable", "FlowLight").toAbsolutePath().normalize()
    val selfTest = args.contentEquals(arrayOf("--check-ui"))
    if (System.getProperty("jpackage.app-path") != null &&
        Path.of(System.getenv("TEMP").orEmpty()).normalize() != root.resolve("data/temp").normalize()) {
        check(!selfTest) { "Invalid portable temporary directory" }
        JOptionPane.showMessageDialog(null, "请从便携目录最外层的 FlowLight.exe 启动。")
        return
    }
    try {
        WinNative.load(root)
    } catch (error: LinkageError) {
        if (selfTest) throw error
        JOptionPane.showMessageDialog(null, "无法加载 Windows 媒体组件，请检查系统版本并完整解压流光。")
        return
    }
    if (selfTest) {
        checkDistribution(root)
        return
    }
    val settings = try {
        PortableSettings(root)
    } catch (error: Exception) {
        JOptionPane.showMessageDialog(null, error.portableHint(
            "无法读取 data/config/settings.properties。请检查权限和文件内容，或先备份并移走该文件以恢复默认设置。配对记录保存在独立目录。"))
        return
    }
    val vault = try {
        WindowsVault(root)
    } catch (error: Exception) {
        JOptionPane.showMessageDialog(null, error.portableHint(
            "无法读写 data/security 中的本地身份。请检查目录权限。若更换了电脑或 Windows 用户，请使用全新解压的便携包重新配对。"))
        return
    }
    application {
        val model = remember { DesktopModel(settings, vault, settings.preferences) }
        LaunchedEffect(model) {
            val monitor = LinkMonitor()
            try {
                while (true) {
                    val links = withContext(Dispatchers.IO) { discoveryLinks() }
                    if (monitor.changed(links, System.currentTimeMillis())) model.networkChanged(links)
                    delay(3000)
                }
            } finally { model.endSearch() }
        }
        var visible by remember { mutableStateOf(true) }
        var quitting by remember { mutableStateOf(false) }
        val windowState = rememberWindowState(width = 940.dp, height = 680.dp)
        fun restore() { visible = true; windowState.isMinimized = false }
        val tray = isTraySupported
        if (tray && model.active) Tray(FlowIcon, tooltip = "流光 FlowLight", onAction = ::restore, menu = {
            Item("打开流光", onClick = ::restore)
            if (model.progress.controls) {
                if (model.progress.mode != Mode.HIDDEN) Item(if (model.progress.mode == Mode.FROZEN) "恢复画面" else "冻结") {
                    model.session?.toggle(Mode.FROZEN)
                }
                Item(if (model.progress.mode == Mode.HIDDEN) "恢复画面" else "隐藏") { model.session?.toggle(Mode.HIDDEN) }
            }
            if (model.progress.canMute) Item(if (model.progress.muted) "开启声音" else "静音") { model.session?.mute() }
            Item("停止投屏") { model.session?.cancel() }
            Item("停止并退出") { quitting = true; model.session?.cancel() }
        })
        LaunchedEffect(model.active) {
            if (!model.active) {
                if (quitting) exitApplication() else if (!visible) restore()
            }
        }
        Window(visible = visible, onCloseRequest = {
            when {
                !model.active -> exitApplication()
                tray -> visible = false
                else -> windowState.isMinimized = true
            }
        }, title = "流光 FlowLight", icon = FlowIcon, state = windowState, onPreviewKeyEvent = { event ->
            when {
                event.type != KeyEventType.KeyUp -> false
                event.key == Key.Escape -> model.form.back(model.progress.stage) { model.session?.cancel() }
                event.key == Key.F5 && !model.active && !model.form.manual -> { model.refresh(); true }
                else -> false
            }
        }) {
            DesktopScreen(model)
        }
    }
}

@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
private fun checkDistribution(root: Path) {
    val data = root.resolve("data").normalize()
    check(Path.of(System.getProperty("user.home")).normalize() == data)
    check(Path.of(System.getProperty("java.io.tmpdir")).normalize() == data.resolve("temp"))
    check(Path.of(System.getProperty("skiko.data.path")).normalize() == data.resolve("cache"))
    for (key in listOf("TEMP", "TMP")) check(Path.of(System.getenv(key)).normalize() == data.resolve("temp"))
    for (key in listOf("JAVA_TOOL_OPTIONS", "_JAVA_OPTIONS", "JDK_JAVA_OPTIONS")) check(System.getenv(key) == null)
    check(Path.of("").toAbsolutePath().normalize() == root)
    check(!System.getProperty("flowlight.version").isNullOrBlank())
    val folder = Files.createTempDirectory(data.resolve("temp"), "selftest-")
    try {
        val prefs = SenderPreferences(audio = false, stats = true, appearance = Appearance.LIGHT, encoding = Encoding.HEVC)
        val keys = Hotkeys("FRMQ", false)
        PortableSettings(folder).write(prefs, keys)
        val saved = PortableSettings(folder)
        check(saved.preferences == prefs && saved.hotkeys() == keys)
        val vault = WindowsVault(folder)
        val device = io.github.zhaibingye.flowlight.transport.Device("0".repeat(64), "Demo")
        vault.save(device)
        val custom = io.github.zhaibingye.flowlight.core.DevicePreferences(audio = false)
        vault.setPreferences(device.fingerprint, custom)
        val reopened = WindowsVault(folder)
        check(reopened.list().single().preferences == custom)
        reopened.remove(device.fingerprint)
        check(WindowsVault(folder).list().isEmpty())
    } finally {
        listOf("data/config/settings.properties", "data/security/identity.dpapi",
            "data/config", "data/security", "data", "").forEach { relative ->
            // A recently closed file can stay delete-pending on Windows.
            for (attempt in 0..10) {
                try {
                    Files.deleteIfExists(folder.resolve(relative))
                    break
                } catch (error: java.nio.file.FileSystemException) {
                    if (attempt == 10) throw error
                    Thread.sleep(50)
                }
            }
        }
    }
    checkEncoders()
    for ((mode, file) in listOf(Appearance.DARK to "preview-940.png", Appearance.LIGHT to "preview-light.png")) {
        val model = DesktopModel(null, null, SenderPreferences(appearance = mode), demo = true)
        val scene = androidx.compose.ui.ImageComposeScene(940, 680) { DesktopScreen(model) }
        try {
            scene.render().use { image ->
                checkNotNull(image.encodeToData()).use { png ->
                    Files.write(data.resolve("temp/$file"), png.bytes)
                }
            }
        } finally { scene.close() }
    }
}
