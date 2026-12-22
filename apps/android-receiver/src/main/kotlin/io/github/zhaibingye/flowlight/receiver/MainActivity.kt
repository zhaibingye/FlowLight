package io.github.zhaibingye.flowlight.receiver

import android.app.Activity
import android.app.ActivityManager
import android.app.AlertDialog
import android.content.pm.PackageManager
import android.net.Network
import android.net.LinkProperties
import android.graphics.Color
import android.graphics.Bitmap
import io.github.zhaibingye.flowlight.media.hardwareHevc
import io.github.zhaibingye.flowlight.media.hardwareCodec
import android.net.ConnectivityManager
import android.os.Build
import android.os.Bundle
import android.text.InputFilter
import android.view.*
import android.widget.EditText
import android.widget.FrameLayout
import io.github.zhaibingye.flowlight.core.Size
import io.github.zhaibingye.flowlight.core.validDeviceName
import io.github.zhaibingye.flowlight.media.DecoderReport
import io.github.zhaibingye.flowlight.media.LocalAvcTest
import io.github.zhaibingye.flowlight.media.RemotePlayback
import io.github.zhaibingye.flowlight.transport.*
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import android.widget.Toast
import java.util.concurrent.Executors
import java.util.concurrent.Future

class MainActivity : Activity() {
    private enum class Page { HOME, SETTINGS, TEST, REPORT, SAVER, PAIR, CAST }

    private lateinit var stage: Stage
    private val prefs by lazy { getSharedPreferences("receiver", MODE_PRIVATE) }
    private val trust by lazy { DeviceTrust(this) }
    private val installation by lazy {
        prefs.getString("discovery", null) ?: discoveryId().also { prefs.edit().putString("discovery", it).apply() }
    }
    private val hasSoftware by lazy {
        java.io.File(applicationInfo.nativeLibraryDir, "libflowavc.so").isFile
    }
    private val forced get() = hasSoftware && prefs.getBoolean("software", false)
    private var advertiser: Advertiser? = null
    private var offered: Offer? = null
    private var qrTask: Future<*>? = null
    private var qrCache: Pair<Endpoint, Bitmap>? = null

    private fun publish() {
        advertiser?.publish(offered?.copy(busy = page !in listOf(Page.HOME, Page.SAVER)))
    }

    @Suppress("DEPRECATION")
    private fun localEndpoint(): Endpoint? {
        val port = server?.port ?: return null
        val nets = listOfNotNull(network.activeNetwork) + network.allNetworks.toList()
        for (net in nets.distinct()) {
            val caps = network.getNetworkCapabilities(net) ?: continue
            if (caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR) ||
                caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN)) continue
            for (addr in network.getLinkProperties(net)?.linkAddresses.orEmpty()) {
                val host = addr.address.hostAddress ?: continue
                val result = runCatching { Endpoint(host, port, installation) }.getOrNull()
                if (result != null) return result
            }
        }
        return null
    }

    private fun showCode(endpoint: Endpoint) {
        val view = stage.place(android.widget.ImageView(this).apply {
            contentDescription = getString(R.string.qr)
            setBackgroundColor(Color.WHITE)
        }, 626, 392, 348, 348)
        val cached = qrCache
        if (cached != null && cached.first == endpoint) {
            view.setImageBitmap(cached.second)
            return
        }
        qrTask?.cancel(true)
        qrTask = worker.submit {
            val bitmap = runCatching {
                val matrix = com.google.zxing.qrcode.QRCodeWriter().encode(endpoint.qr(),
                    com.google.zxing.BarcodeFormat.QR_CODE, 280, 280)
                val row = IntArray(matrix.width)
                Bitmap.createBitmap(matrix.width, matrix.height, Bitmap.Config.RGB_565).also { image ->
                    for (y in 0 until matrix.height) {
                        if (Thread.currentThread().isInterrupted) return@submit
                        for (x in row.indices) row[x] = if (matrix[x, y]) Color.BLACK else Color.WHITE
                        image.setPixels(row, 0, row.size, 0, y, row.size, 1)
                    }
                }
            }.getOrNull()
            runOnUiThread {
                if (!view.isAttachedToWindow || endpoint != offered?.endpoint) return@runOnUiThread
                if (bitmap != null) {
                    qrCache = endpoint to bitmap
                    view.setImageBitmap(bitmap)
                } else view.visibility = View.GONE
            }
        }
    }

    private val worker = Executors.newSingleThreadExecutor()
    private val networkWorker = Executors.newSingleThreadExecutor()
    private val players = Executors.newFixedThreadPool(2)
    private val mediaJobs = mutableListOf<Future<*>>()
    @Volatile private var playback: RemotePlayback? = null
    private var started = false
    private var startingListener = false
    private var server: CastServer? = null
    private var listenerId = 0L
    private var connectionId = 0L
    private var unavailable = false
    private val network by lazy { getSystemService(ConnectivityManager::class.java) }
    private val changes = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(net: Network) = refresh()
        override fun onLinkPropertiesChanged(net: Network, properties: LinkProperties) = refresh()
        override fun onLost(net: Network) = refresh()
        private fun refresh() = runOnUiThread {
            if (!isDestroyed && server != null) {
                stage.removeCallbacks(refreshNetwork)
                stage.postDelayed(refreshNetwork, 250L)
            }
        }
    }

    private val refreshNetwork = Runnable {
        if (!isDestroyed && lastSize != null && server != null) updateNetwork()
    }

    private fun updateNetwork(force: Boolean = false) {
        val next = if (permitted()) localEndpoint() else null
        if (!force && offered?.endpoint == next) return
        if (page == Page.HOME) home(next) else {
            offered = next?.let { Offer(it, deviceName, false) }
            publish()
        }
    }

    private var page = Page.HOME
    private var job: Future<*>? = null
    private var generation = 0L
    private var fromSettings = false
    private var dialog: AlertDialog? = null
    private var lastSize: Size? = null
    private val deviceName get() = prefs.getString("name", null) ?: Build.MODEL.takeIf(::validDeviceName) ?: "FlowLight"
    private val interval get() = prefs.getInt("minutes", 5)
    private val stats get() = prefs.getBoolean("stats", false)
    private val saver = Runnable {
        if (page == Page.HOME && dialog == null) {
            page = Page.SAVER
            stage.reset(false)
            window.attributes = window.attributes.apply { screenBrightness = 0.02f }
        }
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        stage = Stage(this)
        setContentView(stage)
        stage.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            if (stage.width > 0 && stage.height > 0) {
                val size = Size(stage.width, stage.height)
                if (size != lastSize) {
                    lastSize = size
                    stage.post {
                        if (!isDestroyed && page != Page.CAST && page != Page.PAIR) home()
                    }
                }
            }
        }
        if (Build.VERSION.SDK_INT >= 33) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(0) { navigateBack() }
        }
        if (!permitted()) requestPermissions(arrayOf("android.permission.ACCESS_LOCAL_NETWORK"), 37)
    }

    private fun permitted() = Build.VERSION.SDK_INT < 37 ||
        checkSelfPermission("android.permission.ACCESS_LOCAL_NETWORK") == PackageManager.PERMISSION_GRANTED

    override fun onStart() {
        super.onStart()
        started = true
        network.registerNetworkCallback(android.net.NetworkRequest.Builder().build(), changes)
        if (permitted()) listen() else unavailable = true
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, results)
        if (requestCode == 37 && permitted() && server == null) listen()
    }

    override fun onStop() {
        started = false
        startingListener = false
        listenerId++
        network.unregisterNetworkCallback(changes)
        stage.removeCallbacks(refreshNetwork)
        offered = null
        advertiser?.close()
        advertiser = null
        server?.close()
        server = null
        if (page == Page.PAIR || page == Page.CAST) clearRemote()
        stage.removeCallbacks(saver)
        super.onStop()
    }

    @Suppress("DEPRECATION")
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) return
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
            View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_FULLSCREEN or
            View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
            View.SYSTEM_UI_FLAG_LAYOUT_STABLE
    }

    override fun onResume() {
        super.onResume()
        if (page == Page.HOME && lastSize != null) home()
    }

    override fun onPause() {
        stage.removeCallbacks(saver)
        if (page == Page.TEST || page == Page.SAVER) {
            home()
            stage.removeCallbacks(saver)
        }
        super.onPause()
    }

    override fun onDestroy() {
        stopTest()
        stage.removeCallbacks(saver)
        dialog?.dismiss()
        worker.shutdownNow()
        players.shutdownNow()
        networkWorker.shutdownNow()
        super.onDestroy()
    }

    private fun scheduleSaver() {
        stage.removeCallbacks(saver)
        if (page == Page.HOME && interval > 0 && dialog == null) {
            stage.postDelayed(saver, interval * 60_000L)
        }
    }

    override fun onUserInteraction() {
        super.onUserInteraction()
        scheduleSaver()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (page == Page.SAVER) {
            if (event.action == KeyEvent.ACTION_UP) home()
            return true
        }
        if (event.keyCode == KeyEvent.KEYCODE_MENU && page == Page.HOME) {
            if (event.action == KeyEvent.ACTION_UP) settings()
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (page == Page.SAVER) {
            if (event.action == MotionEvent.ACTION_UP) home()
            return true
        }
        return super.dispatchTouchEvent(event)
    }

    // API 33+ uses the framework's registered OnBackInvokedCallback in onCreate.
    @android.annotation.SuppressLint("GestureBackNavigation")
    @Deprecated("Android 7–12 back key")
    override fun onBackPressed() = navigateBack()

    private fun navigateBack() {
        when (page) {
            Page.HOME -> finish()
            Page.SETTINGS, Page.SAVER -> home()
            Page.TEST, Page.REPORT -> leaveTest()
            Page.PAIR, Page.CAST -> {
                server?.disconnect()
                clearRemote()
            }
        }
    }

    private fun home(endpoint: Endpoint? = if (permitted()) localEndpoint() else null): Unit = with(stage) {
        stopTest()
        window.attributes = window.attributes.apply { screenBrightness = -1f }
        page = Page.HOME
        reset()
        val settings = action(getString(R.string.settings), 1376, 43, 158, 78, 34) { settings() }
        val ip = endpoint?.address
        val online = endpoint != null
        offered = endpoint?.let { Offer(it, deviceName, false) }
        publish()
        label("●", 1138, 43, 40, 78, 31, if (online) 0xff00f6eb.toInt() else 0xffffb860.toInt())
        label(getString(when {
            online -> R.string.waiting
            unavailable || ip == null -> R.string.blocked
            else -> R.string.opening
        }), 1186, 43, 185, 78, 35, strong = true)
        label(deviceName, 112, 146, 1376, 164, 108, strong = true, gravity = Gravity.CENTER)
        label(getString(when {
            unavailable -> R.string.open_failed
            ip == null -> R.string.not_connected
            else -> R.string.home_hint
        }), 80, 319, 1440, 70, 40, 0xffd6daed.toInt(), gravity = Gravity.CENTER)
        if (endpoint != null) showCode(endpoint) else {
            qrTask?.cancel(true)
            qrCache = null
        }
        val play = action(getString(if (unavailable) R.string.retry else R.string.local_test),
            64, 765, 325, 84, 35) {
            when {
                !permitted() -> requestPermissions(arrayOf("android.permission.ACCESS_LOCAL_NETWORK"), 37)
                unavailable -> listen()
                else -> startTest(false)
            }
        }
        play.nextFocusUpId = settings.id
        settings.nextFocusDownId = play.id
        play.isFocusableInTouchMode = true
        play.requestFocus()
        label(getString(if (ip != null) R.string.network else R.string.offline),
            425, 770, 400, 72, 32, strong = true)
        label(ip?.let { "IP   $it" } ?: getString(R.string.alpha), 816, 770, 714, 72, 36, 0xffcbd2e6.toInt(), gravity = Gravity.END)
        scheduleSaver()
    }

    private fun releasePlayer() {
        val player = playback
        playback = null
        try { player?.hold() } catch (_: Exception) { /* Always cancel readers on teardown. */ }
        mediaJobs.forEach { it.cancel(true) }
        mediaJobs.clear()
    }

    private fun clearRemote() {
        connectionId++
        releasePlayer()
        window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        home()
    }

    private fun listen() {
        if (!started || startingListener || server != null) return
        startingListener = true
        unavailable = false
        val token = ++listenerId
        networkWorker.execute {
            try {
                val service = CastServer(androidIdentity(), remoteEvents(token),
                    options = ServerOptions({ deviceName }, installation, trust) { !forced && hardwareHevc(it, false) != null },
                    allowed = { address ->
                    // ADB forwards from an isolated API 24 emulator arrive on loopback.
                    // Only the benchmark variant accepts this route. It still requires S1 and mTLS.
                    (address is java.net.Inet4Address && address.isSiteLocalAddress) ||
                        (BuildConfig.BUILD_TYPE == "benchmark" && address.isLoopbackAddress)
                })
                runOnUiThread {
                    if (token != listenerId) service.close() else {
                        startingListener = false
                        server = service
                        advertiser = Advertiser(applicationContext)
                        if (lastSize != null) updateNetwork(force = true)
                    }
                }
                service.listen()
            } catch (_: Exception) {
                runOnUiThread {
                    if (token == listenerId) {
                        startingListener = false
                        advertiser?.close()
                        advertiser = null
                        server = null
                        unavailable = true
                        if (page == Page.CAST || page == Page.PAIR) clearRemote()
                        if (lastSize != null && page == Page.HOME) home()
                    }
                }
            }
        }
    }

    private fun remoteEvents(token: Long) = object : LiveReceiver, PlaybackMonitor {
        private var session = -1L
        private var resuming = false
        override fun playbackCounters() = playback?.let { PlaybackCounters(it.rendered, it.skipped, it.firstPtsUs) }
        private var concealed = false
        private var audioJob: Future<*>? = null

        private fun replaceAudio(player: RemotePlayback, source: MediaSource?) {
            // Invalidate the reader before cancelling it. A late failure must not close a new track.
            player.selectAudio(source)
            audioJob?.let {
                it.cancel(true)
                mediaJobs.remove(it)
            }
            audioJob = null
            if (source == null) return
            audioJob = players.submit {
                try { player.audio(source) } catch (_: Exception) {
                    runOnUiThread {
                        if (relevant() && player === playback && player.accepts(source)) server?.mediaLost()
                    }
                }
            }.also { mediaJobs.add(it) }
        }

        override fun changeAudio(source: MediaSource?): Boolean {
            val ack = CompletableFuture<Boolean>()
            runOnUiThread {
                val player = playback
                if (!relevant() || page != Page.CAST || player == null || player.held) ack.complete(false)
                else try {
                    replaceAudio(player, source)
                    ack.complete(true)
                } catch (_: Exception) { ack.complete(false) }
            }
            return ack.get(2, TimeUnit.SECONDS)
        }

        override val acceptsHold = true

        override fun activeDisplay(): DisplayCaps {
            val mode = getSystemService(android.hardware.display.DisplayManager::class.java)
                .getDisplay(Display.DEFAULT_DISPLAY)?.mode ?: return DisplayCaps.legacy
            val high = Build.VERSION.SDK_INT >= 29 && !forced &&
                !getSystemService(ActivityManager::class.java).isLowRamDevice
            return DisplayCaps(mode.physicalWidth.coerceIn(64, 16384), mode.physicalHeight.coerceIn(64, 16384),
                (mode.refreshRate + 0.5f).toInt().takeIf { it in 1..1000 } ?: 30, high)
        }

        override fun supportsVideo(spec: VideoSpec): Boolean {
            if (!spec.extended) return true
            return activeDisplay().fits(spec) && hardwareCodec(spec, false) != null
        }

        override fun hold(hidden: Boolean): Boolean {
            val ack = CompletableFuture<Boolean>()
            runOnUiThread {
                val player = playback
                val protectedReconnect = resuming && page == Page.PAIR && player == null
                if (!relevant() || (!protectedReconnect && page != Page.CAST) || (concealed && !hidden)) {
                    ack.complete(false)
                    return@runOnUiThread
                }
                try {
                    val expected = session
                    if (protectedReconnect) {
                        // The old surface is gone. Stay black without recreating either decoder.
                        stage.reset(false)
                        page = Page.CAST
                        resuming = false
                    }
                    player?.hold()
                    mediaJobs.forEach { it.cancel(true) }
                    mediaJobs.clear()
                    audioJob = null
                    stage.findViewWithTag<View>("liveStats")?.visibility = View.GONE
                    if (hidden && !concealed) {
                        concealed = true
                        stage.addView(View(this@MainActivity).apply { setBackgroundColor(Color.BLACK) },
                            FrameLayout.LayoutParams(-1, -1))
                    }
                    stage.postOnAnimation {
                        ack.complete(relevant() && expected == session && player === playback && page == Page.CAST)
                    }
                } catch (_: Exception) { ack.complete(false) }
            }
            return ack.get(2, TimeUnit.SECONDS)
        }
        private fun relevant() = token == listenerId && session == connectionId

        override fun pin(value: String) = admit(value)
        override fun trusted() = admit(null)

        private fun admit(pin: String?): Boolean {
            val result = CompletableFuture<Boolean>()
            var prompt = -1L // Only accessed on the UI thread.
            runOnUiThread {
                if (result.isDone || token != listenerId || lastSize == null || dialog != null ||
                    (page != Page.HOME && page != Page.SAVER)) {
                    result.complete(false)
                    return@runOnUiThread
                }
                session = ++connectionId
                prompt = session
                page = Page.PAIR
                publish()
                stage.removeCallbacks(saver)
                window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                window.attributes = window.attributes.apply { screenBrightness = -1f }
                if (pin != null) showPin(pin)
                if (!result.complete(true) && relevant()) clearRemote()
            }
            // An expired worker must not leave a late PIN prompt covering the idle screen.
            return try { result.get(3, TimeUnit.SECONDS) } catch (failure: Exception) {
                result.cancel(false)
                runOnUiThread {
                    if (relevant() && prompt == session && page == Page.PAIR) clearRemote()
                }
                throw failure
            }
        }

        private fun showPin(value: String) {
            stage.reset()
            stage.label(getString(R.string.pair_title), 70, 170, 1460, 110, 65, strong = true, gravity = Gravity.CENTER)
            stage.label(value.chunked(3).joinToString("  "), 70, 303, 1460, 237, 190, strong = true, gravity = Gravity.CENTER)
            val hint = stage.label("", 70, 631, 1460, 82, 37, gravity = Gravity.CENTER)
            val end = android.os.SystemClock.elapsedRealtime() + 60000
            val tick = object : Runnable {
                override fun run() {
                    if (!relevant() || !hint.isAttachedToWindow) return
                    val seconds = (end - android.os.SystemClock.elapsedRealtime() + 999) / 1000
                    hint.text = getString(R.string.pair_expiry, seconds.coerceAtLeast(0))
                    if (seconds > 0) hint.postDelayed(this, 1000)
                }
            }
            hint.post(tick)
        }

        override fun recovering(rotation: Boolean) = runOnUiThread {
            if (!relevant()) return@runOnUiThread
            releasePlayer()
            audioJob = null
            resuming = true
            session = ++connectionId
            page = Page.PAIR
            stage.reset(false)
            val expected = session
            stage.postDelayed({
                if (!concealed && relevant() && session == expected && page == Page.PAIR) {
                    stage.reset(false)
                    stage.label(getString(if (rotation) R.string.rotating else R.string.recovering),
                        50, 365, 1500, 150, 54, strong = true, gravity = Gravity.CENTER)
                }
            }, if (rotation) 450L else 3000L)
        }

        override fun authenticated() = runOnUiThread {
            if (!relevant()) return@runOnUiThread
            if (resuming) return@runOnUiThread
            stage.reset()
            stage.label(getString(R.string.authorizing), 50, 350, 1500, 170, 68, strong = true, gravity = Gravity.CENTER)
        }

        override fun stream(spec: VideoSpec, video: MediaSource, audio: MediaSource?, presented: () -> Unit) =
            runOnUiThread {
                if (!relevant()) return@runOnUiThread
                val shield = concealed || resuming || playback?.held == true
                page = Page.CAST
                resuming = false
                releasePlayer()
                stage.reset(false)
                val view = SurfaceView(this@MainActivity)
                val size = Size(spec.width, spec.height).fitInside(Size(stage.width, stage.height))
                val playing = session
                lateinit var player: RemotePlayback
                fun current() = relevant() && playing == session && player === playback && !player.held
                fun disconnect(source: MediaSource? = null) = runOnUiThread {
                    if (current() && (source == null || player.accepts(source))) server?.mediaLost()
                }
                player = RemotePlayback(::disconnect, forced)
                playback = player
                val curtain = if (shield) View(this@MainActivity).apply { setBackgroundColor(Color.BLACK) } else null
                view.holder.addCallback(object : SurfaceHolder.Callback {
                    override fun surfaceCreated(holder: SurfaceHolder) {
                        if (!current()) return
                        val surface = holder.surface
                        mediaJobs.add(players.submit {
                            try {
                                player.video(video, spec, surface) {
                                    runOnUiThread first@{
                                        if (!current()) return@first
                                        curtain?.let(stage::removeView)
                                        concealed = false
                                        if (audio != null) replaceAudio(player, audio)
                                        presented()
                                    }
                                }
                            } catch (_: Exception) { disconnect() }
                        })
                    }
                    override fun surfaceChanged(holder: SurfaceHolder, format: Int, w: Int, h: Int) = Unit
                    override fun surfaceDestroyed(holder: SurfaceHolder) = disconnect()
                })
                stage.addView(view, FrameLayout.LayoutParams(size.width, size.height, Gravity.CENTER))
                if (curtain != null) stage.addView(curtain, FrameLayout.LayoutParams(-1, -1))
                if (stats) {
                    val overlay = stage.label("", 54, 34, 1492, 58, 26, gravity = Gravity.CENTER)
                    overlay.tag = "liveStats"
                    overlay.setBackgroundColor(0xb0000000.toInt())
                    val ticker = object : Runnable {
                        var started = android.os.SystemClock.elapsedRealtime()
                        var frames = 0L
                        var bytes = 0L
                        override fun run() {
                            if (playing != session || !relevant() || !overlay.isAttachedToWindow ||
                                overlay.visibility != View.VISIBLE || page != Page.CAST) return
                            val now = android.os.SystemClock.elapsedRealtime()
                            val elapsed = (now - started).coerceAtLeast(1)
                            val rendered = player.rendered
                            val total = video.bytesRead
                            val skew = player.skewMs?.let { "$it ms" } ?: "—"
                            overlay.text = getString(R.string.live_stats, spec.width, spec.height,
                                (rendered - frames) * 1000 / elapsed, (total - bytes) * 8 / elapsed, player.skipped, skew)
                            started = now
                            frames = rendered
                            bytes = total
                            overlay.postDelayed(this, 1000)
                        }
                    }
                    overlay.postDelayed(ticker, 1000)
                }
            }

        override fun ended(interrupted: Boolean) = runOnUiThread {
            audioJob = null
            concealed = false
            resuming = false
            if (relevant()) {
                clearRemote()
                if (interrupted) Toast.makeText(this@MainActivity, R.string.pair_end, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun settings(focus: Int = 0): Unit = with(stage) {
        page = Page.SETTINGS
        publish()
        removeCallbacks(saver)
        reset()
        val back = action(getString(R.string.back), 1310, 40, 220, 80, 36) { home() }
        label(getString(R.string.settings), 78, 162, 490, 154, 102, strong = true)
        label(deviceName, 83, 342, 493, 92, 46, strong = true)
        val rows = listOf(R.string.device, R.string.trusted, R.string.screensaver,
            R.string.stats, R.string.info, R.string.about) + if (hasSoftware) listOf(R.string.software_option) else emptyList()
        val values = listOf(deviceName, trust.list().size.toString(), delayLabel(interval),
            getString(if (stats) R.string.enabled else R.string.disabled), "", "", getString(if (forced) R.string.enabled else R.string.disabled))
        val actions = rows.mapIndexed { index, title ->
            val y = 140 + index * 95
            val row = action("", 601, y, 930, 90, 39) {
                when (index) {
                    0 -> rename()
                    1 -> trustedDevices()
                    2 -> chooseDelay()
                    3 -> {
                        prefs.edit().putBoolean("stats", !stats).apply()
                        settings(3)
                    }
                    4 -> diagnostics()
                    5 -> about()
                    6 -> {
                        prefs.edit().putBoolean("software", !forced).apply()
                        settings(6)
                    }
                }
            }
            row.contentDescription = getString(title) + " " + values[index]
            label(getString(title), 653, y, 358, 90, 39, strong = true)
            label(values[index], 1017, y, 422, 90, 34, gravity = Gravity.END)
            label("›", 1460, y, 42, 90, 51)
            place(View(context).apply { setBackgroundColor(0x58ffffff) }, 633, y + 92, 864, 2)
            row
        }
        back.nextFocusDownId = actions.first().id
        actions.forEachIndexed { index, row ->
            row.nextFocusUpId = actions.getOrNull(index - 1)?.id ?: back.id
            row.nextFocusDownId = actions.getOrNull(index + 1)?.id ?: row.id
            row.nextFocusRightId = back.id
        }
        back.nextFocusLeftId = actions[focus].id
        actions[focus].isFocusableInTouchMode = true
        actions[focus].requestFocus()
    }

    private fun show(builder: AlertDialog.Builder): AlertDialog {
        stage.removeCallbacks(saver)
        return builder.create().also { current ->
            dialog = current
            current.setOnDismissListener {
                if (dialog === current) {
                    dialog = null
                    if (!isDestroyed && !isFinishing) scheduleSaver()
                }
            }
            current.show()
        }
    }

    private fun message(title: Int, text: String) {
        show(AlertDialog.Builder(this).setTitle(title).setMessage(text).setPositiveButton(android.R.string.ok, null))
    }

    private fun about() {
        val version = BuildConfig.VERSION_NAME.removeSuffix("-lite").removeSuffix("-test")
        val info = getString(R.string.version, BuildConfig.VERSION_NAME)
        val current = show(AlertDialog.Builder(this).setTitle(R.string.about)
            .setMessage(info + "\n\n" + getString(R.string.update_note))
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.check_updates, null))
        val check = current.getButton(AlertDialog.BUTTON_POSITIVE)
        check.setOnClickListener {
            check.isEnabled = false
            current.setMessage(info + "\n\n" + getString(R.string.checking_updates))
            worker.execute {
                val result = ReleaseCheck.check(version)
                runOnUiThread {
                    if (dialog !== current || !current.isShowing || isDestroyed) return@runOnUiThread
                    check.isEnabled = true
                    current.setMessage(info + "\n\n" + result.message + "\n" +
                        io.github.zhaibingye.flowlight.core.RELEASES_URL)
                }
            }
        }
    }

    private fun trustedDevices() {
        val devices = trust.list()
        if (devices.isEmpty()) {
            message(R.string.trusted, getString(R.string.no_trust))
            return
        }
        val rows = devices.map { it.name + "  ·  " + it.fingerprint.take(8) } + getString(R.string.clear_all)
        show(AlertDialog.Builder(this).setTitle(R.string.trusted)
            .setItems(rows.toTypedArray()) { _, i ->
                val selected = devices.getOrNull(i)
                show(AlertDialog.Builder(this).setTitle(R.string.revoke)
                    .setMessage(selected?.name ?: getString(R.string.clear_all))
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(R.string.confirm_revoke) { _, _ ->
                        (selected?.let { listOf(it) } ?: devices).forEach { trust.remove(it.fingerprint) }
                        settings(1)
                    })
            }.setNegativeButton(android.R.string.cancel, null))
    }

    private fun rename() {
        val field = EditText(this).apply {
            setSingleLine()
            filters = arrayOf(InputFilter.LengthFilter(96))
            setText(deviceName)
            selectAll()
        }
        val editor = show(AlertDialog.Builder(this).setTitle(R.string.device).setView(field)
            .setNegativeButton(android.R.string.cancel, null).setPositiveButton(R.string.save, null))
        editor.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val value = field.text.toString().trim()
            if (validDeviceName(value)) {
                prefs.edit().putString("name", value).apply()
                editor.dismiss()
                settings()
            } else field.error = getString(R.string.invalid_name)
        }
    }

    private fun delayLabel(value: Int) =
        if (value == 0) getString(R.string.disabled) else getString(R.string.minutes, value)

    private fun chooseDelay() {
        val minutes = listOf(1, 5, 10, 30, 0)
        show(AlertDialog.Builder(this).setTitle(R.string.screensaver)
            .setSingleChoiceItems(minutes.map(::delayLabel).toTypedArray(), minutes.indexOf(interval)) { d, i ->
                prefs.edit().putInt("minutes", minutes[i]).apply()
                d.dismiss()
                settings(2)
            })
    }

    private fun diagnostics() {
        val report = ReceiverDiagnostics(applicationContext)
        val variant = when {
            forced -> R.string.decoder_forced
            hasSoftware -> R.string.decoder_full
            else -> R.string.decoder_lite
        }
        val current = show(AlertDialog.Builder(this).setTitle(R.string.info)
            .setMessage(R.string.diagnosing)
            .setNegativeButton(android.R.string.cancel, null)
            .setNeutralButton(R.string.codec_info, null)
            .setPositiveButton(R.string.sample) { _, _ -> startTest(true) })
        var codecs = false
        var request = 0
        val switch = current.getButton(AlertDialog.BUTTON_NEUTRAL)
        fun readPage() {
            val id = ++request
            val showCodecs = codecs
            val width = stage.width
            val height = stage.height
            val port = offered?.endpoint?.port
            current.setTitle(if (codecs) R.string.codec_info else R.string.info)
            current.setMessage(getString(R.string.diagnosing))
            switch.setText(if (codecs) R.string.info else R.string.codec_info)
            worker.execute {
                val result = runCatching {
                    if (showCodecs) report.codecs(variant) else report.device(width, height, port)
                }.getOrElse { getString(R.string.diagnosis_failed) }
                runOnUiThread {
                    if (request == id && dialog === current && current.isShowing && !isDestroyed) {
                        current.setMessage(result)
                    }
                }
            }
        }
        switch.setOnClickListener { codecs = !codecs; readPage() }
        readPage()
    }

    private fun stopTest() {
        generation++
        job?.cancel(true)
        job = null
    }

    private fun leaveTest() {
        stopTest()
        if (fromSettings) settings(4) else home()
    }

    private fun startTest(settings: Boolean) {
        stage.removeCallbacks(saver)
        stopTest()
        val token = generation
        fromSettings = settings
        page = Page.TEST
        publish()
        stage.reset(false)
        val size = Size(1280, 720).fitInside(Size(stage.width, stage.height))
        val view = SurfaceView(this)
        view.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                if (generation != token || job != null) return
                val surface = holder.surface
                job = worker.submit {
                    val result = try {
                        Result.success(LocalAvcTest(resources, R.raw.calibration).play(surface))
                    } catch (failure: Exception) {
                        Result.failure(failure)
                    }
                    runOnUiThread {
                        if (token != generation || isDestroyed) return@runOnUiThread
                        result.fold(::showReport) {
                            leaveTest()
                            message(R.string.failed, getString(R.string.failed_details, it.javaClass.simpleName))
                        }
                    }
                }
            }

            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit

            override fun surfaceDestroyed(holder: SurfaceHolder) {
                if (generation != token) return
                stopTest()
                stage.post {
                    if (page == Page.TEST && generation == token + 1 && !isDestroyed) {
                        leaveTest()
                        message(R.string.failed, getString(R.string.cancelled))
                    }
                }
            }
        })
        stage.addView(view, FrameLayout.LayoutParams(size.width, size.height, Gravity.CENTER))
        if (stats) stage.label(getString(R.string.stats_label), 940, 40, 580, 54, 27,
            Color.WHITE, gravity = Gravity.END).setBackgroundColor(0xb0000000.toInt())
    }

    private fun showReport(report: DecoderReport): Unit = with(stage) {
        stopTest()
        page = Page.REPORT
        reset()
        val kind = getString(when (report.hardware) {
            true -> R.string.hardware
            false -> R.string.software
            null -> R.string.unknown
        })
        fun mib(kb: Long) = if (kb > 0) "%.1f".format(kb / 1024.0) else "—"
        val title = getString(if (report.frames == 240) R.string.test_pass else R.string.partial)
        label(title, 86, 170, 1410, 114, 74, strong = true)
        label(kind + "　·　" + report.name, 91, 289, 1410, 60, 36, 0xff9eeafe.toInt())
        val values = listOf(R.string.frames to "${report.frames} / 240",
            R.string.first to "${report.firstSubmitMs} ms", R.string.elapsed to "${report.elapsedMs} ms")
        place(View(context).apply { setBackgroundColor(0xd9071029.toInt()) }, 78, 392, 1444, 262)
        values.forEachIndexed { index, (name, value) ->
            val x = 120 + index * 455
            label(getString(name), x, 407, 438, 54, 31, 0xffbdc8e9.toInt())
            label(value, x, 460, 438, 87, 62, strong = true)
        }
        label(getString(R.string.memory, mib(report.beforePssKb), mib(report.playbackPssKb),
            mib(report.releasedPssKb)), 120, 564, 1360, 66, 32)
        val again = action(getString(R.string.again), 887, 717, 305, 102, 38) { startTest(fromSettings) }
        val done = action(getString(R.string.done), 1220, 717, 302, 102, 38, true) { leaveTest() }
        done.nextFocusLeftId = again.id
        done.isFocusableInTouchMode = true
        done.requestFocus()
    }
}
