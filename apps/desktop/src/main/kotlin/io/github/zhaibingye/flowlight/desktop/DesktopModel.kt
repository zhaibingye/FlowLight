package io.github.zhaibingye.flowlight.desktop

import androidx.compose.runtime.*
import io.github.zhaibingye.flowlight.core.SenderPreferences
import io.github.zhaibingye.flowlight.sender.ui.*
import io.github.zhaibingye.flowlight.transport.*
import java.awt.EventQueue
import kotlin.concurrent.thread

internal data class Hotkeys(val keys: String = "FBMQ", val enabled: Boolean = true) {
    init {
        require(keys.length == 4 && keys.all { it in 'A'..'Z' || it == '-' })
        require(keys.filterNot { it == '-' }.let { it.toSet().size == it.length })
    }
}

internal class DesktopModel(
    val settings: PortableSettings?, private val vault: WindowsVault?, val initial: SenderPreferences,
    val demo: Boolean = false,
) {
    private var search: DesktopSearch? = null
    val form = ConnectionForm()
    private var offers = emptyList<Offer>()
    private var nearby by mutableStateOf(emptyList<Nearby>())
    private var saved by mutableStateOf(emptyList<Saved>())
    private var searching by mutableStateOf(false)
    var progress by mutableStateOf(Progress())
        private set
    var source by mutableStateOf<Source?>(null)
    var sources by mutableStateOf(emptyList<Source>())
    var windows by mutableStateOf(false)
    private var keysThread: Thread? = null
    var keys by mutableStateOf(settings?.hotkeys() ?: Hotkeys())
    var shortcutNote by mutableStateOf("")
    var warning by mutableStateOf(settings?.warning.orEmpty())
    var session by mutableStateOf<DesktopSession?>(null)
        private set
    var preferences by mutableStateOf(initial)
        private set
    val active get() = progress.stage != CastStage.Idle

    init {
        if (demo) {
            source = Source(1,0,0,1920,1080,"显示器 1 · 主屏")
            sources = listOfNotNull(source)
            nearby = listOf(Nearby("客厅投影仪", "192.168.1.12", "", false, "demo"),
                Nearby("会议室", "192.168.1.24", "", true, null))
        } else {
            refreshSources(false)
            refresh()
        }
    }

    fun refreshSources(window: Boolean) {
        if (active || demo) return
        windows = window
        sources = Source.list(window)
        val current = source
        source = sources.firstOrNull { it.handle == current?.handle && it.pid == current.pid && it.tid == current.tid }
            ?: if (window) null else sources.firstOrNull()
    }

    private fun devices() {
        saved = vault?.list().orEmpty().map { Saved(it.name, it.fingerprint, it.preferences) }
        nearby = offers.receivers(vault).map {
            Nearby(it.name, it.endpoint.address, it.endpoint.id, it.busy, vault?.find(it.endpoint)?.fingerprint)
        }
    }

    fun refresh() = search(null)

    private fun search(links: List<DiscoveryLink>?) {
        if (active || demo) return
        search?.close()
        offers = emptyList()
        searching = true
        devices()
        search = DesktopSearch { current, running ->
            offers = current
            devices()
            searching = running
        }.also { it.start(links) }
    }

    fun networkChanged(links: List<DiscoveryLink>) {
        if (!active && !demo) search(links)
    }

    fun endSearch() {
        search?.close()
        search = null
        searching = false
    }

    private fun connect(address: String, id: String, prefs: SenderPreferences) {
        if (active || demo || vault == null) return
        val selected = source
        if (selected == null) { progress = Progress(text = "请先选择投屏来源。"); return }
        val target = runCatching { Endpoint.manual(address).copy(id = id) }.getOrNull()
        if (target == null) { progress = Progress(text = "请填写有效的局域网 IPv4 地址和端口。"); return }
        endSearch()
        progress = Progress(CastStage.Connecting, "正在等待投影仪响应…")
        shortcutNote = ""
        val cast = DesktopSession(selected, prefs, vault, target, offers.alternativesFor(target)) { next ->
            EventQueue.invokeLater {
                progress = next
                if (next.stage == CastStage.Live && keysThread == null) startKeys()
                if (!active) {
                    session = null
                    keysThread?.interrupt()
                    keysThread = null
                    devices()
                    refresh()
                }
            }
        }
        session = cast
        thread(name = "FlowLight control", isDaemon = true) { cast.run() }
    }

    private fun startKeys() {
        val shortcuts = keys
        val cast = session ?: return
        if (!shortcuts.enabled) return
        keysThread = thread(isDaemon = true, name = "FlowLight shortcuts") {
            val registered = mutableListOf<Int>()
            val conflicts = mutableListOf<Char>()
            try {
                shortcuts.keys.forEachIndexed { i, key ->
                    if (i < 2 && !progress.controls || i == 2 && windows) return@forEachIndexed
                    if (key != '-') {
                        if (WinNative.hotkey(i+1, key.code)) registered.add(i+1) else conflicts.add(key)
                    }
                }
                if (conflicts.isNotEmpty()) EventQueue.invokeLater {
                    if (session === cast) shortcutNote = "快捷键被占用，未启用  " + conflicts.joinToString { "Ctrl+Alt+$it" }
                }
                while (!Thread.currentThread().isInterrupted) {
                    when (WinNative.command()) {
                        1 -> cast.toggle(Mode.FROZEN)
                        2 -> cast.toggle(Mode.HIDDEN)
                        3 -> cast.mute()
                        4 -> cast.cancel()
                    }
                    Thread.sleep(35)
                }
            } catch (_: InterruptedException) {
                // All registrations belong to this thread.
            } finally { registered.forEach { WinNative.hotkey(it, 0) } }
        }
    }

    fun persist(value: SenderPreferences, shortcuts: Hotkeys = keys): Boolean {
        return try {
            settings?.write(value, shortcuts)
            preferences = value
            keys = shortcuts
            warning = ""
            true
        } catch (error: Exception) {
            warning = error.portableHint("偏好未保存。请检查程序目录的写入权限和可用空间。")
            false
        }
    }

    fun casting() = Casting(progress.stage, progress.text, ::connect,
        { code, persist -> session?.submit(code, persist) }, { session?.cancel() },
        nearby, saved, searching, ::refresh, {}, { key ->
            runCatching { vault?.remove(key); devices() }
                .onSuccess { warning = "" }.onFailure { warning = it.portableHint("无法更新已记住的设备。") }
        }, allowScan = false, destination = session?.destination, save = { key, value ->
            runCatching { vault?.setPreferences(key, value); devices() }
                .onSuccess { warning = "" }.onFailure { warning = it.portableHint("无法保存设备偏好。") }
        })
}
