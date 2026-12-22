package io.github.zhaibingye.flowlight.sender

import android.app.*
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build

class ProjectionService : Service() {
    private var owner: Attempt? = null
    private var capture: MediaProjection? = null
    private var callback: MediaProjection.Callback? = null

    // Main thread only. Invalidate callbacks first, including those already queued at stop().
    internal fun releaseCapture(attempt: Attempt) {
        if (owner !== attempt) return
        val projection = capture ?: return
        capture = null
        val listener = callback
        callback = null
        if (listener != null) {
            val _ = runCatching { projection.unregisterCallback(listener) }
        }
        val _ = runCatching { projection.stop() }
    }

    internal fun finish(attempt: Attempt) {
        if (owner !== attempt) return
        releaseCapture(attempt)
        owner = null
        stopSelf()
    }

    override fun onBind(intent: Intent?) = null

    @Suppress("DEPRECATION")
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "stop") {
            val current = owner
            if (current == null) stopSelf(startId)
            else if (intent.getLongExtra("attempt", -1) == current.id) {
                current.cancel("")
                finish(current)
            }
            return START_NOT_STICKY
        }
        val attempt = Sender.active
        if (attempt == null || attempt.stopping || intent?.getLongExtra("attempt", -1) != attempt.id) {
            if (owner == null) stopSelf()
            return START_NOT_STICKY
        }
        if (owner != null) return START_NOT_STICKY
        owner = attempt
        try {
            val channel = NotificationChannel("sharing", getString(R.string.notification_channel),
                NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
            val stop = PendingIntent.getService(this, attempt.id.toInt(),
                Intent(this, ProjectionService::class.java).setAction("stop").putExtra("attempt", attempt.id),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_CANCEL_CURRENT)
            val open = PendingIntent.getActivity(this, 2,
                Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
            val notification = Notification.Builder(this, channel.id).setSmallIcon(R.drawable.flow_mark)
                .setContentTitle(getString(R.string.notification)).setContentIntent(open)
                .addAction(Notification.Action.Builder(null, getString(R.string.stop), stop).build())
                .setOngoing(true).build()
            if (Build.VERSION.SDK_INT >= 29) startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
            else startForeground(1, notification)
            val grant = checkNotNull(intent.getParcelableExtra<Intent>("grant"))
            val projection = checkNotNull(getSystemService(MediaProjectionManager::class.java)
                .getMediaProjection(Activity.RESULT_OK, grant))
            capture = projection
            val listener = object : MediaProjection.Callback() {
                private fun current() = owner === attempt && capture === projection
                override fun onCapturedContentVisibilityChanged(isVisible: Boolean) {
                    if (current()) attempt.visibilityChanged(isVisible)
                }
                override fun onCapturedContentResize(width: Int, height: Int) {
                    if (current()) attempt.resize(width, height)
                }
                override fun onStop() {
                    if (current()) attempt.cancel("屏幕共享已结束。")
                }
            }
            callback = listener
            projection.registerCallback(listener, Sender.main)
            attempt.granted(this, projection)
        } catch (_: Exception) {
            attempt.cancel("无法获得系统录屏授权。")
            finish(attempt)
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        owner?.let { attempt ->
            releaseCapture(attempt)
            owner = null
            attempt.cancel("")
        }
        super.onDestroy()
    }
}
