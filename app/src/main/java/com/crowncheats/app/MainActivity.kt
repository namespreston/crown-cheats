package com.crowncheats.app

import android.Manifest
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.crowncheats.app.core.CaptureService
import com.crowncheats.app.ui.CrownTheme
import com.crowncheats.app.ui.Dashboard

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = application as CrownApp
        if (Build.VERSION.SDK_INT >= 33) {
            registerForActivityResult(ActivityResultContracts.RequestPermission()) {}
                .launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        setContent { CrownTheme { Content(app) } }
    }

    @Composable
    private fun Content(app: CrownApp) {
        val ctx = LocalContext.current
        val ui by app.gameState.state.collectAsStateWithLifecycle()
        val settings by app.settings.settings.collectAsStateWithLifecycle()
        val stats by app.stats.stats.collectAsStateWithLifecycle()
        val logs by app.logger.logs.collectAsStateWithLifecycle()
        val taught by app.closeLearner.count.collectAsStateWithLifecycle()
        val a11y by app.accessibility.enabled.collectAsStateWithLifecycle()

        val projection = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
            val data = r.data
            if (r.resultCode == RESULT_OK && data != null) {
                ctx.startForegroundService(
                    Intent(ctx, CaptureService::class.java)
                        .setAction(CaptureService.ACTION_START)
                        .putExtra(CaptureService.EXTRA_CODE, r.resultCode)
                        .putExtra(CaptureService.EXTRA_DATA, data)
                )
            } else {
                app.logger.log("Screen capture permission was denied", "WARN")
            }
        }

        Dashboard(
            ui = ui, settings = settings, stats = stats, logs = logs, accessibilityOn = a11y, taught = taught,
            onStart = {
                if (settings.gamePackage.isBlank()) app.logger.log("Select a game first", "WARN")
                else projection.launch((getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager).createScreenCaptureIntent())
            },
            onTeach = { app.coordinator.setTeaching(!app.coordinator.isTeaching()) },
            onForget = { app.closeLearner.clear(settings.gamePackage) },
            onPause = { app.coordinator.togglePause() },
            onStop = { startService(Intent(this, CaptureService::class.java).setAction(CaptureService.ACTION_STOP)) },
            onAutoplay = { v -> app.settings.update { it.copy(autoplay = v) } },
            onHelixTap = { v -> app.settings.update { it.copy(helixTap = v) } },
            onAutoAds = { v -> app.settings.update { it.copy(autoDismissAds = v) } },
            onPickGame = { pkg, label -> app.settings.update { it.copy(gamePackage = pkg, gameLabel = label) } },
            onOpenA11y = { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) },
            onOpenGame = {
                packageManager.getLaunchIntentForPackage(settings.gamePackage)?.let { startActivity(it) }
            },
        )
    }
}
