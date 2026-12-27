package com.crowncheats.app.core

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjectionManager
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.IntentCompat
import com.crowncheats.app.CrownApp
import com.crowncheats.app.MainActivity

/** Foreground service that owns the MediaProjection session and the automation loop. */
class CaptureService : Service() {
    companion object {
        const val ACTION_START = "com.crowncheats.app.START"
        const val ACTION_STOP = "com.crowncheats.app.STOP"
        const val ACTION_TEACH = "com.crowncheats.app.TEACH"
        const val EXTRA_CODE = "code"
        const val EXTRA_DATA = "data"
        private const val CHANNEL = "crown_running"
        private const val NOTIF_ID = 1
    }

    private var capture: ScreenCaptureManager? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val app = application as CrownApp
        if (intent?.action == ACTION_STOP) {
            app.coordinator.stop()
            shutdown()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_TEACH) {
            app.coordinator.setTeaching(!app.coordinator.isTeaching())
            startInForeground()
            return START_NOT_STICKY
        }
        val data = intent?.let { IntentCompat.getParcelableExtra(it, EXTRA_DATA, Intent::class.java) }
        val code = intent?.getIntExtra(EXTRA_CODE, 0) ?: 0
        if (data == null || code == 0) {
            stopSelf()
            return START_NOT_STICKY
        }
        startInForeground()
        try {
            val mpm = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val projection = mpm.getMediaProjection(code, data)
            val cap = ScreenCaptureManager(this, projection)
            cap.onStopped = {
                app.coordinator.stop()
                shutdown()
            }
            cap.start()
            capture = cap
            app.coordinator.start(cap) { releaseCapture() }
        } catch (e: Exception) {
            app.logger.log("Could not start screen capture: ${e.message}", "ERROR")
            shutdown()
        }
        return START_NOT_STICKY
    }

    private fun startInForeground() {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Crown Cheats running", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(
            this, 1, Intent(this, CaptureService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE,
        )
        val teachOn = (application as CrownApp).coordinator.isTeaching()
        val teach = PendingIntent.getService(
            this, 2, Intent(this, CaptureService::class.java).setAction(ACTION_TEACH), PendingIntent.FLAG_IMMUTABLE,
        )
        val n: Notification = NotificationCompat.Builder(this, CHANNEL)
            .setContentTitle("Crown Cheats is running")
            .setContentText(if (teachOn) "Teach mode: close the ad yourself" else "Monitoring the game screen")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setOngoing(true)
            .setContentIntent(open)
            .addAction(0, if (teachOn) "Done teaching" else "Teach ad close", teach)
            .addAction(0, "Stop", stop)
            .build()
        ServiceCompat.startForeground(this, NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
    }

    private fun releaseCapture() {
        capture?.release()
        capture = null
    }

    private fun shutdown() {
        releaseCapture()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        (application as CrownApp).coordinator.stop()
        releaseCapture()
        super.onDestroy()
    }
}
