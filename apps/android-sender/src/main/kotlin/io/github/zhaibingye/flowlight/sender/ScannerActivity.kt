@file:Suppress("DEPRECATION")
package io.github.zhaibingye.flowlight.sender

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.camera2.*
import android.media.ImageReader
import android.os.*
import android.view.Surface
import android.view.TextureView
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import io.github.zhaibingye.flowlight.core.Appearance
import io.github.zhaibingye.flowlight.sender.ui.palette
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.google.zxing.BinaryBitmap
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader

/** A foreground-only camera. Analyze luminance in memory, never request storage. */
class ScannerActivity : ComponentActivity(), TextureView.SurfaceTextureListener {
    private val worker = HandlerThread("QR").apply { start() }
    private val handler = Handler(worker.looper)
    private lateinit var preview: TextureView
    private var camera: CameraDevice? = null
    private var reader: ImageReader? = null
    private var surface: Surface? = null
    private var active = false
    private var generation = 0
    private var done = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window, false)
        preview = TextureView(this).apply { surfaceTextureListener = this@ScannerActivity }
        val appearance = Appearance.from(getSharedPreferences("sender", MODE_PRIVATE).getString("appearance", null))
        setContent { SenderTheme(appearance) {
            Column(Modifier.fillMaxSize().background(palette.background).safeDrawingPadding().padding(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                BasicText("扫描投影仪上的流光二维码", style = TextStyle(color = palette.text, fontSize = 20.sp))
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    AndroidView({ preview }, Modifier.fillMaxWidth().aspectRatio(0.75f))
                }
                Box(Modifier.fillMaxWidth().height(56.dp).clickable { finish() }, contentAlignment = Alignment.Center) {
                    BasicText("取消扫码", style = TextStyle(color = palette.accent, fontSize = 17.sp))
                }
            }
        } }
    }

    private fun failed(token: Int) = runOnUiThread {
        if (active && token == generation && !done) {
            done = true
            setResult(RESULT_CANCELED, Intent().putExtra("failed", true))
            finish()
        }
    }

    private fun start(texture: SurfaceTexture) {
        if (!active || surface != null || done) return
        val token = ++generation
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) return failed(token)
        try {
            val manager = getSystemService(CameraManager::class.java)
            val id = manager.cameraIdList.firstOrNull {
                manager.getCameraCharacteristics(it)[CameraCharacteristics.LENS_FACING] == CameraCharacteristics.LENS_FACING_BACK
            } ?: manager.cameraIdList.first()
            val map = checkNotNull(manager.getCameraCharacteristics(id)[CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP])
            val sizes = map.getOutputSizes(SurfaceTexture::class.java)
            val size = map.getOutputSizes(ImageFormat.YUV_420_888).filter { it.width <= 1280 && it in sizes }
                .minBy { kotlin.math.abs(it.width - 960) }
            val scanner = QRCodeReader()
            val images = ImageReader.newInstance(size.width, size.height, ImageFormat.YUV_420_888, 3)
            reader = images
            val y = ByteArray(size.width * size.height)
            var last = 0L
            images.setOnImageAvailableListener({ source ->
                val image = runCatching { source.acquireLatestImage() }.getOrNull() ?: return@setOnImageAvailableListener
                try {
                    val now = SystemClock.elapsedRealtime()
                    if (now - last < 250) return@setOnImageAvailableListener
                    last = now
                    val plane = image.planes[0]
                    val buffer = plane.buffer
                    for (i in 0 until image.height) {
                        buffer.position(i * plane.rowStride)
                        buffer.get(y, i * image.width, image.width)
                    }
                    val pixels = PlanarYUVLuminanceSource(y, size.width, size.height, 0, 0, size.width, size.height, false)
                    val result = scanner.decode(BinaryBitmap(HybridBinarizer(pixels))).text
                    runOnUiThread {
                        if (active && generation == token && !done) {
                            done = true
                            setResult(RESULT_OK, Intent().putExtra("code", result.take(129)))
                            finish()
                        }
                    }
                } catch (_: Exception) {
                    // Incomplete frame or QR not yet in view.
                } finally { scanner.reset(); image.close() }
            }, handler)
            texture.setDefaultBufferSize(size.width, size.height)
            val display = Surface(texture)
            surface = display
            manager.openCamera(id, object : CameraDevice.StateCallback() {
                override fun onOpened(device: CameraDevice) {
                    if (generation != token || !active) { device.close(); return }
                    camera = device
                    try {
                        val request = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                            addTarget(display)
                            addTarget(images.surface)
                        }.build()
                        device.createCaptureSession(listOf(display, images.surface), object : CameraCaptureSession.StateCallback() {
                            override fun onConfigured(session: CameraCaptureSession) {
                                if (generation != token) { session.close(); return }
                                try { session.setRepeatingRequest(request, null, handler) }
                                catch (_: Exception) { failed(token) }
                            }
                            override fun onConfigureFailed(session: CameraCaptureSession) = failed(token)
                        }, null)
                    } catch (_: Exception) { failed(token) }
                }
                override fun onDisconnected(device: CameraDevice) { device.close(); failed(token) }
                override fun onError(device: CameraDevice, error: Int) { device.close(); failed(token) }
            }, null)
        } catch (_: Exception) { failed(token) }
    }

    private fun release() {
        generation++
        camera?.close()
        camera = null
        reader?.let { old -> handler.post { old.close() } }
        reader = null
        surface?.release()
        surface = null
    }

    override fun onResume() { super.onResume(); active = true; preview.surfaceTexture?.let(::start) }
    override fun onPause() { active = false; release(); super.onPause() }
    override fun onDestroy() { worker.quitSafely(); super.onDestroy() }
    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, w: Int, h: Int) = start(texture)
    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean { release(); return true }
    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit
    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, w: Int, h: Int) = Unit
}
