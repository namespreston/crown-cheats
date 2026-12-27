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

/** Keeps the periodic root screenshot detection alive while the app is in the background. No capture permission is involved. */
class RootDetectionService : Service() {
    companion object {
        const val ACTION_START = "com.crowncheats.app.ROOT_START"
        const val ACTION_STOP = "com.crowncheats.app.ROOT_STOP"
        private const val CHANNEL = "crown_root"
        private const val NOTIF_ID = 2
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val app = application as CrownApp
        if (intent?.action == ACTION_STOP) {
            app.rootDetection.stop()
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Crown Cheats root detection", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(
            this, 3, Intent(this, RootDetectionService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE,
        )
        val n = NotificationCompat.Builder(this, CHANNEL)
            .setContentTitle("Crown Cheats root detection")
            .setContentText("Taking periodic screenshots")
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setOngoing(true)
            .setContentIntent(open)
            .addAction(0, "Stop", stop)
            .build()
        ServiceCompat.startForeground(this, NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        app.rootDetection.onFatal = {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
        app.rootDetection.start()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        (application as CrownApp).rootDetection.onFatal = null
        (application as CrownApp).rootDetection.stop(silent = true)
        super.onDestroy()
    }
}
