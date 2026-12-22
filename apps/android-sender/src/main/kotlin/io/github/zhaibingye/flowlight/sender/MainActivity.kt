package io.github.zhaibingye.flowlight.sender

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkRequest
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.BackHandler
import androidx.activity.result.contract.ActivityResultContracts.*
import androidx.compose.runtime.*
import io.github.zhaibingye.flowlight.transport.*
import io.github.zhaibingye.flowlight.core.Encoding
import io.github.zhaibingye.flowlight.core.Appearance
import io.github.zhaibingye.flowlight.core.RELEASES_URL
import androidx.core.content.edit
import androidx.core.net.toUri
import io.github.zhaibingye.flowlight.core.SenderPreferences
import io.github.zhaibingye.flowlight.sender.ui.*

class MainActivity : ComponentActivity() {
    private var waiting: Attempt? = null
    private var soundRequest: Attempt? = null
    private var systemPicker by mutableStateOf(false)
    private val trust by lazy { DeviceTrust(applicationContext) }
    private var browser: Browser? = null
    private var routes = emptyList<Offer>()
    private var nearby by mutableStateOf<List<Nearby>>(emptyList())
    private var saved by mutableStateOf<List<Saved>>(emptyList())
    private var searching by mutableStateOf(false)
    private var foreground = false
    private var requested = false
    private var pending: Endpoint? = null
    private var pendingPrefs = SenderPreferences()
    private val timeout = Runnable { searching = false }
    private val network by lazy { getSystemService(ConnectivityManager::class.java) }
    private var watchingNetwork = false
    private val localLinks = mutableMapOf<Network, Set<android.net.LinkAddress>>()
    private val refreshAfterSwitch = Runnable {
        if (foreground && Sender.stage == CastStage.Idle && hasLan()) refresh()
    }
    private val changes = object : ConnectivityManager.NetworkCallback() {
        override fun onLost(network: Network) {
            if (localLinks.remove(network) != null) changed()
        }
        override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
            if (!watchingNetwork) return
            val local = linkProperties.linkAddresses.filter {
                it.address is java.net.Inet4Address && it.address.isSiteLocalAddress
            }.toSet()
            val previous = if (local.isEmpty()) localLinks.remove(network) else localLinks.put(network, local)
            // Registration immediately reports existing links. The initial search is already active.
            if (previous.orEmpty() != local && (previous != null || !searching)) changed()
        }
        private fun changed() {
            if (!watchingNetwork) return
            Sender.main.removeCallbacks(refreshAfterSwitch)
            Sender.main.postDelayed(refreshAfterSwitch, 600)
        }
    }
    private val lan = registerForActivityResult(RequestPermission()) { granted ->
        val endpoint = pending
        pending = null
        if (!granted) Sender.detail = "未获局域网访问权限，允许后可刷新或连接。"
        else if (endpoint != null) connect(endpoint, pendingPrefs)
        else refresh()
    }
    private val scanner = registerForActivityResult(StartActivityForResult()) { result ->
        if (result.resultCode == RESULT_OK) {
            val endpoint = runCatching { Endpoint.scan(result.data?.getStringExtra("code").orEmpty()) }.getOrNull()
            if (endpoint != null) connect(endpoint, pendingPrefs)
            else Sender.detail = "二维码无效，请扫描流光接收端上的二维码。"
        } else if (result.data?.getBooleanExtra("failed", false) == true) {
            Sender.detail = "无法使用相机，请改用手动连接。"
        }
    }
    private val camera = registerForActivityResult(RequestPermission()) {
        if (it) scanner.launch(Intent(this, ScannerActivity::class.java))
        else Sender.detail = "未获相机权限，仍可从附近设备或手动 IP 连接。"
    }
    private fun scan(prefs: SenderPreferences) {
        pendingPrefs = prefs
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
            scanner.launch(Intent(this, ScannerActivity::class.java))
        else camera.launch(Manifest.permission.CAMERA)
    }
    private fun hasLan() = Build.VERSION.SDK_INT < 37 ||
        checkSelfPermission("android.permission.ACCESS_LOCAL_NETWORK") == PackageManager.PERMISSION_GRANTED

    private fun endSearch() {
        Sender.main.removeCallbacks(timeout)
        browser?.close()
        browser = null
        searching = false
    }

    private fun refresh() {
        endSearch()
        if (!foreground || Sender.stage != CastStage.Idle) return
        routes = emptyList()
        nearby = emptyList()
        saved = trust.list().map { Saved(it.name, it.fingerprint, it.preferences) }
        if (!hasLan()) {
            requested = true
            lan.launch("android.permission.ACCESS_LOCAL_NETWORK")
            return
        }
        searching = true
        browser = Browser(applicationContext) { offers ->
            routes = offers
            nearby = offers.receivers(trust).map {
                Nearby(it.name, it.endpoint.address, it.endpoint.id, it.busy, trust.find(it.endpoint)?.fingerprint)
            }
        }.also { it.start() }
        Sender.main.postDelayed(timeout, 3000)
    }

    override fun onResume() {
        super.onResume()
        foreground = true
        if (browser == null && (!requested || hasLan())) refresh()
    }
    override fun onStart() {
        super.onStart()
        watchingNetwork = runCatching {
            network.registerNetworkCallback(NetworkRequest.Builder().build(), changes, Sender.main)
        }.isSuccess
    }
    override fun onStop() {
        foreground = false
        if (watchingNetwork) {
            watchingNetwork = false
            network.unregisterNetworkCallback(changes)
        }
        Sender.main.removeCallbacks(refreshAfterSwitch)
        localLinks.clear()
        endSearch()
        super.onStop()
    }
    private val enableSound = registerForActivityResult(RequestPermission()) { granted ->
        val owner = soundRequest
        soundRequest = null
        if (owner != null && owner === Sender.active && !owner.stopping && Sender.soundOn == false) {
            if (granted) owner.changeSound(true)
            else Sender.detail = "未获声音权限，继续投送画面。"
        }
    }

    private fun toggleSound() {
        val owner = Sender.active ?: return
        val enabled = Sender.soundOn ?: return
        if (!enabled && checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            if (soundRequest != null) return
            soundRequest = owner
            enableSound.launch(Manifest.permission.RECORD_AUDIO)
        } else owner.changeSound(!enabled)
    }

    private val audio = registerForActivityResult(RequestPermission()) {
        if (waiting === Sender.active && waiting != null) capture()
    }
    private val projection = registerForActivityResult(StartActivityForResult()) { result ->
        val attempt = waiting ?: return@registerForActivityResult
        waiting = null
        if (attempt !== Sender.active || attempt.stopping) return@registerForActivityResult
        if (result.resultCode != RESULT_OK || result.data == null) {
            attempt.cancel("已取消屏幕共享")
            return@registerForActivityResult
        }
        try {
            startForegroundService(Intent(this, ProjectionService::class.java)
                .putExtra("attempt", attempt.id).putExtra("grant", result.data))
        } catch (_: Exception) { attempt.cancel("无法启动投屏服务，请保持流光在前台并重试。") }
    }

    private fun connect(endpoint: Endpoint, prefs: SenderPreferences, alternatives: List<Endpoint> = emptyList()) {
        if (!hasLan()) {
            pending = endpoint
            pendingPrefs = prefs
            lan.launch("android.permission.ACCESS_LOCAL_NETWORK")
        } else Sender.begin(endpoint, prefs, trust, alternatives, systemPicker)
    }

    private fun capture() {
        val manager = getSystemService(MediaProjectionManager::class.java)
        val owner = waiting ?: return
        val prompt = if (Build.VERSION.SDK_INT >= 34 && !owner.systemPicker) {
            manager.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
        } else manager.createScreenCaptureIntent()
        projection.launch(prompt)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window, false)
        val settings = getSharedPreferences("sender", MODE_PRIVATE)
        systemPicker = Build.VERSION.SDK_INT >= 34 && settings.getBoolean("systemPicker", false)
        val initial = SenderPreferences.from(settings.getString("quality", null), settings.getBoolean("audio", true))
            .copy(encoding = Encoding.entries.firstOrNull { it.name == settings.getString("encoding", null) }
                ?: Encoding.AUTO, reconnect = settings.getBoolean("reconnect", true), stats = settings.getBoolean("stats", false),
                appearance = Appearance.from(settings.getString("appearance", null)))
        val releases = ReleaseActions(BuildConfig.VERSION_NAME, { ReleaseCheck.check(BuildConfig.VERSION_NAME) }) {
            runCatching { startActivity(Intent(Intent.ACTION_VIEW, RELEASES_URL.toUri())) }.isSuccess
        }
        setContent {
            var preferences by remember { mutableStateOf(initial) }
            val stage = Sender.stage
            LaunchedEffect(stage) {
                if (stage == CastStage.Pin) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                if (stage == CastStage.Consent && waiting == null) {
                    val attempt = Sender.active ?: return@LaunchedEffect
                    waiting = attempt
                    if (Build.VERSION.SDK_INT >= 29 && !attempt.systemPicker && attempt.prefs.audio &&
                        checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                        audio.launch(Manifest.permission.RECORD_AUDIO)
                    } else capture()
                }
                if (stage == CastStage.Idle) {
                    waiting = null
                    soundRequest = null
                    if (browser == null && (!requested || hasLan())) refresh()
                } else endSearch()
            }
            val ui = Casting(stage, Sender.detail, { address, id, prefs ->
                val target = runCatching { Endpoint.manual(address).copy(id = id) }.getOrNull()
                if (target == null) Sender.detail = "请输入投影端显示的局域网 IPv4 地址，可附端口。"
                else connect(target, prefs, routes.alternativesFor(target))
            }, { code, remember -> Sender.active?.submit(code, remember) }, { Sender.active?.cancel("") },
                nearby, saved, searching, ::refresh, ::scan, { key ->
                    trust.remove(key)
                    Sender.detail = "已忘记设备，下次连接需要重新配对。"
                    refresh()
                }, save = { key, value ->
                    runCatching { trust.setPreferences(key, value) }.onSuccess {
                        saved = trust.list().map { Saved(it.name, it.fingerprint, it.preferences) }
                        Sender.detail = ""
                    }.onFailure { Sender.detail = "无法保存设备偏好，请重试。" }
                }, releases = releases, destination = Sender.active?.destination)
            val form = remember { ConnectionForm() }
            BackHandler(enabled = (stage == CastStage.Idle && form.manual) || stage == CastStage.Pin) {
                form.back(stage, ui.cancel)
            }
            SenderTheme(preferences.appearance) {
                SenderScreen(preferences, Build.VERSION.SDK_INT >= 29 && !systemPicker, ui, form = form, controls = {
                    ProtectionButtons(Sender.confirmed) { Sender.active?.request(it) }
                    SessionSoundButton(Sender.soundOn, ::toggleSound)
                }, systemPicker = systemPicker.takeIf { Build.VERSION.SDK_INT >= 34 }, onPickerChange = { selected ->
                    systemPicker = selected
                    settings.edit { putBoolean("systemPicker", selected) }
                }) { value ->
                    preferences = value
                    settings.edit {
                        putString("quality", value.quality.name)
                        putBoolean("audio", value.audio)
                        putString("encoding", value.encoding.name)
                        putBoolean("reconnect", value.reconnect)
                        putBoolean("stats", value.stats)
                        putString("appearance", value.appearance.name)
                    }
                }
            }
        }
    }

    override fun onDestroy() {
        if (Sender.stage !in listOf(CastStage.Starting, CastStage.Live, CastStage.Reconnecting)) Sender.active?.cancel("")
        super.onDestroy()
    }
}

@Composable
internal fun ComponentActivity.SenderTheme(appearance: Appearance, content: @Composable () -> Unit) {
    FlowTheme(appearance) {
        val light = !palette.dark
        SideEffect {
            androidx.core.view.WindowCompat.getInsetsController(window, window.decorView).apply {
                isAppearanceLightStatusBars = light
                isAppearanceLightNavigationBars = light
            }
        }
        content()
    }
}
