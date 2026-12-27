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
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.crowncheats.app.core.CaptureService
import com.crowncheats.app.core.RootCaptureService
import com.crowncheats.app.core.RootDetectionService
import com.crowncheats.app.ui.CapturePanel
import com.crowncheats.app.ui.RootDetectionPanel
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
        val cap by app.captureStatus.collectAsStateWithLifecycle()
        val root by app.rootDetection.ui.collectAsStateWithLifecycle()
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

        val pickRef = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
            if (uri != null) {
                val ok = app.references.import(uri, "ref_${System.currentTimeMillis()}.png")
                app.logger.log(if (ok) "Reference image added" else "That file is not a usable image", if (ok) "INFO" else "WARN")
                app.rootDetection.refreshReferences()
            }
        }
        val refNames = remember(root.references) { app.references.list().map { it.name } }

        Dashboard(
            ui = ui, settings = settings, stats = stats, logs = logs, accessibilityOn = a11y, taught = taught,
            onStart = {
                if (settings.gamePackage.isBlank()) app.logger.log("Select a game first", "WARN")
                else if (settings.captureBackend == "root") {
                    app.activeBackend = "root"
                    startForegroundService(Intent(ctx, RootCaptureService::class.java).setAction(RootCaptureService.ACTION_START))
                } else projection.launch((getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager).createScreenCaptureIntent())
            },
            onTeach = { app.coordinator.setTeaching(!app.coordinator.isTeaching()) },
            onForget = { app.closeLearner.clear(settings.gamePackage) },
            onPause = { app.coordinator.togglePause() },
            onStop = {
                if (app.activeBackend == "root") startService(Intent(this, RootCaptureService::class.java).setAction(RootCaptureService.ACTION_STOP))
                else startService(Intent(this, CaptureService::class.java).setAction(CaptureService.ACTION_STOP))
            },
            onAutoplay = { v -> app.settings.update { it.copy(autoplay = v) } },
            onHelixTap = { v -> app.settings.update { it.copy(helixTap = v) } },
            onAutoAds = { v -> app.settings.update { it.copy(autoDismissAds = v) } },
            onPickGame = { pkg, label -> app.settings.update { it.copy(gamePackage = pkg, gameLabel = label) } },
            onOpenA11y = { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) },
            onOpenGame = {
                packageManager.getLaunchIntentForPackage(settings.gamePackage)?.let { startActivity(it) }
            },
            capturePanel = {
                CapturePanel(
                    cap = cap, root = root, settings = settings, running = ui.running,
                    onBackend = { b -> app.settings.update { it.copy(captureBackend = b) } },
                    onInterval = { ms -> app.settings.update { it.copy(frameIntervalMs = ms) } },
                    onCheckRoot = { app.rootDetection.checkRootAsync() },
                )
            },
            rootPanel = {
                RootDetectionPanel(
                    root = root, settings = settings, referenceNames = refNames,
                    onCheckRoot = { app.rootDetection.checkRootAsync() },
                    onStart = { startForegroundService(Intent(ctx, RootDetectionService::class.java).setAction(RootDetectionService.ACTION_START)) },
                    onStop = { startService(Intent(ctx, RootDetectionService::class.java).setAction(RootDetectionService.ACTION_STOP)) },
                    onDiagnostics = { app.rootDetection.runDiagnostics() },
                    onInterval = { app.rootDetection.setInterval(it) },
                    onThreshold = { v -> app.settings.update { it.copy(rootThreshold = v) } },
                    onAddReference = { pickRef.launch("image/*") },
                    onDeleteReference = { n -> app.references.list().firstOrNull { it.name == n }?.let { app.references.delete(it) }; app.rootDetection.refreshReferences() },
                )
            },
        )
    }
}
