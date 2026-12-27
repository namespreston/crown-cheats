package com.crowncheats.app.core

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.crowncheats.app.CrownApp
import com.crowncheats.app.MainActivity

/**
 * Foreground service for the primary (root) capture backend: owns the [RootScreenshotCapture] and the
 * automation loop. It never creates a MediaProjection, so it cannot take the projection slot from other apps.
 */
class RootCaptureService : Service() {
    companion object {
        const val ACTION_START = "com.crowncheats.app.ROOTCAP_START"
        const val ACTION_STOP = "com.crowncheats.app.ROOTCAP_STOP"
        const val ACTION_TEACH = "com.crowncheats.app.ROOTCAP_TEACH"
        private const val CHANNEL = "crown_root_capture"
        private const val NOTIF_ID = 3
    }

    private var capture: RootScreenshotCapture? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val app = application as CrownApp
        when (intent?.action) {
            ACTION_STOP -> { shutdown(); return START_NOT_STICKY }
            ACTION_TEACH -> {
                app.coordinator.setTeaching(!app.coordinator.isTeaching())
                startInForeground()
                return START_NOT_STICKY
            }
        }
        startInForeground()
        if (capture != null) return START_NOT_STICKY
        app.activeBackend = "root"
        val cap = RootScreenshotCapture(this, app.captureStatus, { app.settings.settings.value.frameIntervalMs.coerceIn(100, 2000) }, app.logger)
        cap.onFatal = { app.coordinator.stop(); shutdown() }
        capture = cap
        cap.start()
        app.coordinator.start(cap) { }
        return START_NOT_STICKY
    }

    private fun startInForeground() {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Crown Cheats root capture", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 4, Intent(this, RootCaptureService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        val teach = PendingIntent.getService(this, 5, Intent(this, RootCaptureService::class.java).setAction(ACTION_TEACH), PendingIntent.FLAG_IMMUTABLE)
        val teachOn = (application as CrownApp).coordinator.isTeaching()
        val n = NotificationCompat.Builder(this, CHANNEL)
            .setContentTitle("Crown Cheats is running")
            .setContentText(if (teachOn) "Teach mode: close the ad yourself" else "Root screenshot capture")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setOngoing(true)
            .setContentIntent(open)
            .addAction(0, if (teachOn) "Done teaching" else "Teach ad close", teach)
            .addAction(0, "Stop", stop)
            .build()
        ServiceCompat.startForeground(this, NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    }

    private fun shutdown() {
        val app = application as CrownApp
        app.coordinator.stop()
        capture?.release()
        capture = null
        app.activeBackend = ""
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        val app = application as CrownApp
        if (capture != null) {
            app.coordinator.stop()
            capture?.release()
            capture = null
        }
        super.onDestroy()
    }
}
