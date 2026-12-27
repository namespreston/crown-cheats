package com.crowncheats.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.aspectRatio
import android.content.Intent
import androidx.compose.ui.graphics.toArgb
import com.crowncheats.app.core.CaptureState
import com.crowncheats.app.core.CaptureStatus
import com.crowncheats.app.core.DiagStatus
import com.crowncheats.app.core.OverlayKind
import com.crowncheats.app.core.RootState
import com.crowncheats.app.core.RootUi
import com.crowncheats.app.core.Settings
import com.crowncheats.app.core.Stats
import com.crowncheats.app.core.UiState
import com.crowncheats.app.data.LogEntry

private val Gold = Color(0xFFFFC83D)
private val Bg = Color(0xFF0B0D12)
private val Surface1 = Color(0xFF151923)
private val Muted = Color(0xFF8A92A6)
private val timeFmt = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US)

@Composable
fun CrownTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Gold, onPrimary = Color.Black, background = Bg, surface = Surface1,
            onSurface = Color(0xFFE8EAF0), onBackground = Color(0xFFE8EAF0), secondary = Color(0xFF6C8CFF),
        ),
        content = content,
    )
}

@Composable
fun Dashboard(
    ui: UiState, settings: Settings, stats: Stats, logs: List<LogEntry>, accessibilityOn: Boolean, taught: Int,
    onTeach: () -> Unit, onForget: () -> Unit,
    onStart: () -> Unit, onPause: () -> Unit, onStop: () -> Unit,
    onAutoplay: (Boolean) -> Unit, onAutoAds: (Boolean) -> Unit, onHelixTap: (Boolean) -> Unit,
    onPickGame: (String, String) -> Unit, onOpenA11y: () -> Unit, onOpenGame: () -> Unit,
    rootPanel: @Composable () -> Unit = {},
    capturePanel: @Composable () -> Unit = {},
) {
    var picking by remember { mutableStateOf(false) }
    if (picking) GamePicker({ picking = false }) { pkg, label -> picking = false; onPickGame(pkg, label) }

    LazyColumn(
        Modifier.fillMaxSize().background(Bg).padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Row(Modifier.padding(top = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("♛", color = Gold, fontSize = 34.sp)
                Column(Modifier.padding(start = 10.dp)) {
                    Text("CROWN CHEATS", fontWeight = FontWeight.Black, fontSize = 22.sp, color = Gold)
                    Text("Autonomous gaming AI", color = Muted, fontSize = 12.sp)
                }
            }
        }
        item {
            Panel("Setup") {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Selected game", color = Muted, fontSize = 12.sp)
                        Text(settings.gameLabel.ifBlank { "None selected" }, fontWeight = FontWeight.SemiBold)
                    }
                    OutlinedButton(onClick = { picking = true }) { Text("Choose") }
                    if (settings.gamePackage.isNotBlank()) TextButton(onClick = onOpenGame) { Text("Open") }
                }
                Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Accessibility service (touch - classic mode only)", color = Muted, fontSize = 12.sp)
                        Text(if (accessibilityOn) "Enabled" else "Disabled - required for taps",
                            color = if (accessibilityOn) Color(0xFF4ADE80) else Color(0xFFF87171))
                    }
                    if (!accessibilityOn) OutlinedButton(onClick = onOpenA11y) { Text("Enable") }
                }
            }
        }
        item { capturePanel() }
        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onStart, enabled = !ui.running, modifier = Modifier.weight(1f)) {
                    Icon(Icons.Filled.PlayArrow, null); Text("Start AI")
                }
                OutlinedButton(onClick = onPause, enabled = ui.running, modifier = Modifier.weight(1f)) {
                    Icon(Icons.Filled.Pause, null); Text(if (ui.paused) "Resume" else "Pause")
                }
                Button(
                    onClick = onStop, enabled = ui.running, modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFB91C1C), contentColor = Color.White),
                ) { Icon(Icons.Filled.Stop, null); Text("Stop") }
            }
        }
        item {
            Panel("Controls") {
                ToggleRow("Autoplay (AI plays the game)", settings.autoplay, onAutoplay)
                ToggleRow("Automatic ad dismissal", settings.autoDismissAds, onAutoAds)
                ToggleRow("Crown Crush: steer by tapping (off = drag)", settings.helixTap, onHelixTap)
            }
        }
        item {
            Panel("Teach the AI to close ads") {
                Text(
                    "1) Start the AI and open your game.  2) When an ad shows, press Teach (or the notification button 'Teach ad close').  " +
                        "3) Close the ad yourself - tap the close button. Crown Cheats keeps your taps working and learns the button.  4) Press Done teaching.",
                    color = Muted, fontSize = 12.sp,
                )
                Text("Taught close buttons for this game: $taught", Modifier.padding(top = 8.dp), fontWeight = FontWeight.SemiBold)
                Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = onTeach, enabled = ui.running) { Text(if (ui.teaching) "Done teaching" else "Teach: I'll close an ad") }
                    if (taught > 0) OutlinedButton(onClick = onForget) { Text("Forget") }
                }
                if (ui.teaching) Text("Teaching ON - your taps are being watched", color = Gold, modifier = Modifier.padding(top = 6.dp))
            }
        }
        item { rootPanel() }
        item { Preview(ui) }
        item {
            Panel("AI status") {
                Info("Game status", ui.status)
                Info("Objective", ui.objective)
                Info("Advertisement", ui.adStatus)
                if (ui.variables.isNotEmpty()) Info("Tracked", ui.variables.entries.joinToString { "${it.key}: ${it.value}" })
                Info("Learned situations", ui.learnedStates.toString())
                Text("AI confidence ${(ui.confidence * 100).toInt()}%", color = Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
                LinearProgressIndicator(progress = { ui.confidence.coerceIn(0f, 1f) }, Modifier.fillMaxWidth().padding(top = 4.dp))
            }
        }
        item {
            Panel("Statistics") {
                Row(Modifier.fillMaxWidth()) {
                    Stat("Gameplay time", formatTime(stats.playTimeSec), Modifier.weight(1f))
                    Stat("Actions", stats.actions.toString(), Modifier.weight(1f))
                }
                Row(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                    Stat("Ads detected", stats.adsDetected.toString(), Modifier.weight(1f))
                    Stat("Ads dismissed", stats.adsDismissed.toString(), Modifier.weight(1f))
                }
            }
        }
        item { Text("Activity log", fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 4.dp)) }
        items(logs.take(100)) { e ->
            Text(
                "${timeFmt.format(java.util.Date(e.time))}  ${e.message}",
                fontSize = 12.sp,
                color = when (e.level) { "ERROR" -> Color(0xFFF87171); "WARN" -> Gold; else -> Muted },
            )
        }
        item { Box(Modifier.padding(bottom = 24.dp)) }
    }
}

@Composable
private fun Panel(title: String, content: @Composable () -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = Surface1), shape = RoundedCornerShape(16.dp)) {
        Column(Modifier.padding(14.dp).fillMaxWidth()) {
            Text(title, fontWeight = FontWeight.Bold, color = Gold, modifier = Modifier.padding(bottom = 8.dp))
            content()
        }
    }
}

@Composable
private fun ToggleRow(label: String, value: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Switch(checked = value, onCheckedChange = onChange)
    }
}

@Composable
private fun Info(label: String, value: String) {
    Column(Modifier.padding(vertical = 3.dp)) {
        Text(label, color = Muted, fontSize = 12.sp)
        Text(value, fontSize = 14.sp)
    }
}

@Composable
private fun Stat(label: String, value: String, modifier: Modifier) {
    Column(modifier) {
        Text(value, fontSize = 22.sp, fontWeight = FontWeight.Bold)
        Text(label, color = Muted, fontSize = 12.sp)
    }
}

private fun formatTime(sec: Long) = "%d:%02d:%02d".format(sec / 3600, sec / 60 % 60, sec % 60)

@Composable
private fun Preview(ui: UiState) {
    Panel("Live preview") {
        val bmp = ui.preview
        if (bmp == null) {
            Text("Start the AI to see the live screen with detections.", color = Muted)
            return@Panel
        }
        Box(
            Modifier.fillMaxWidth().heightIn(max = 420.dp).clip(RoundedCornerShape(10.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Box(Modifier.aspectRatio(bmp.width.toFloat() / bmp.height).heightIn(max = 420.dp)) {
                Image(bmp.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds)
                Canvas(Modifier.fillMaxSize()) {
                    val sx = size.width / ui.frameW
                    val sy = size.height / ui.frameH
                    val paint = android.graphics.Paint().apply { textSize = 22f; isAntiAlias = true }
                    ui.overlays.forEach { o ->
                        val color = when (o.kind) {
                            OverlayKind.TEXT -> Color(0x8864B5F6)
                            OverlayKind.OBJECT -> Color(0xFF4ADE80)
                            OverlayKind.AD_CONTROL -> Color(0xFFF87171)
                            OverlayKind.TARGET -> Gold
                        }
                        val tl = Offset(o.box.l * sx, o.box.t * sy)
                        drawRect(color, tl, Size(o.box.w * sx, o.box.h * sy), style = Stroke(if (o.kind == OverlayKind.TARGET) 4f else 2f))
                        if (o.kind != OverlayKind.TEXT) {
                            paint.color = color.copy(alpha = 1f).toArgb()
                            drawContext.canvas.nativeCanvas.drawText(o.label, tl.x, (tl.y - 4f).coerceAtLeast(20f), paint)
                        }
                        if (o.kind == OverlayKind.TARGET) {
                            drawCircle(color, 14f, Offset(o.box.cx * sx, o.box.cy * sy), style = Stroke(3f))
                        }
                    }
                }
            }
        }
        Text("Blue: OCR text   Green: objects   Red: ad controls   Gold: intended tap", color = Muted, fontSize = 11.sp, modifier = Modifier.padding(top = 6.dp))
    }
}

@Composable
private fun GamePicker(onDismiss: () -> Unit, onPick: (String, String) -> Unit) {
    val ctx = LocalContext.current
    val apps = remember {
        val pm = ctx.packageManager
        pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .map { it.activityInfo.packageName to it.loadLabel(pm).toString() }
            .filter { it.first != ctx.packageName }
            .distinctBy { it.first }
            .sortedBy { it.second.lowercase() }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
        title = { Text("Choose your game") },
        text = {
            LazyColumn(Modifier.heightIn(max = 400.dp)) {
                items(apps) { (pkg, label) ->
                    Column(Modifier.fillMaxWidth().clickable { onPick(pkg, label) }.padding(vertical = 8.dp)) {
                        Text(label, fontWeight = FontWeight.SemiBold)
                        Text(pkg, color = Muted, fontSize = 11.sp)
                    }
                }
            }
        },
    )
}

/** Root screenshot detection: needs only root (su) - no Accessibility Service, no MediaProjection. */
@Composable
fun RootDetectionPanel(
    root: RootUi, settings: Settings, referenceNames: List<String>,
    onCheckRoot: () -> Unit, onStart: () -> Unit, onStop: () -> Unit, onDiagnostics: () -> Unit,
    onInterval: (Long) -> Unit, onThreshold: (Float) -> Unit, onAddReference: () -> Unit, onDeleteReference: (String) -> Unit,
) {
    val green = Color(0xFF4ADE80)
    val red = Color(0xFFF87171)
    Panel("Root screenshot detection") {
        Text(
            "Takes periodic screenshots with su + /system/bin/screencap and matches them against your reference images. " +
                "Needs root only.",
            color = Muted, fontSize = 12.sp,
        )
        Info("Root permission", root.rootStatus.state.name.replace('_', ' ') + " - " + root.rootStatus.detail)
        if (root.rootStatus.state == RootState.NO_SU || root.rootStatus.state == RootState.DENIED) {
            Text(
                "Root is not available to Crown Cheats. Enable root for this app in VMOS (root manager / settings) and press Check root.",
                color = red, fontSize = 12.sp,
            )
        }
        Info("screencap", root.screencap)
        Info("Screenshot capture", root.captureStatus + if (root.shots + root.failures > 0) "  (${root.shots} ok, ${root.failures} failed)" else "")
        Info("Last screenshot", root.lastShot)
        Info("Last detection", root.lastDetection)
        root.thumbnail?.let {
            Image(
                it.asImageBitmap(), "Last screenshot", Modifier.padding(top = 6.dp).heightIn(max = 240.dp).clip(RoundedCornerShape(10.dp)),
                contentScale = ContentScale.Fit,
            )
        }
        Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (root.running) Button(
                onClick = onStop,
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFB91C1C), contentColor = Color.White),
            ) { Text("Stop detection") }
            else Button(onClick = onStart) { Text("Start detection") }
            OutlinedButton(onClick = onCheckRoot) { Text("Check root") }
        }
        Text("Screenshot interval: ${settings.rootIntervalMs / 1000.0} s", Modifier.padding(top = 10.dp), color = Muted, fontSize = 12.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(1000L, 2000L, 3000L, 5000L, 10000L).forEach { ms ->
                if (ms == settings.rootIntervalMs) Button(onClick = { onInterval(ms) }, contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 10.dp)) { Text("${ms / 1000}s") }
                else OutlinedButton(onClick = { onInterval(ms) }, contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 10.dp)) { Text("${ms / 1000}s") }
            }
        }
        Text("Match confidence threshold: ${(settings.rootThreshold * 100).toInt()}%", Modifier.padding(top = 10.dp), color = Muted, fontSize = 12.sp)
        androidx.compose.material3.Slider(value = settings.rootThreshold, onValueChange = onThreshold, valueRange = 0.5f..0.99f)

        Text("Reference images (${referenceNames.size})", Modifier.padding(top = 6.dp), fontWeight = FontWeight.SemiBold)
        Text("Add small screenshots of the things you want found. None are bundled.", color = Muted, fontSize = 12.sp)
        referenceNames.forEach { n ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                val m = root.matches.firstOrNull { it.name == n }
                Text(
                    n + (m?.let { "  ${(it.confidence * 100).toInt()}%" + if (it.found) " @(${it.x},${it.y})" else "" } ?: ""),
                    Modifier.weight(1f), fontSize = 13.sp, color = if (m?.found == true) green else Color.Unspecified,
                )
                TextButton(onClick = { onDeleteReference(n) }) { Text("Remove") }
            }
        }
        OutlinedButton(onClick = onAddReference) { Text("Add reference image") }

        Text("Diagnostics", Modifier.padding(top = 12.dp), fontWeight = FontWeight.SemiBold)
        OutlinedButton(onClick = onDiagnostics, enabled = !root.diagRunning) { Text(if (root.diagRunning) "Running..." else "Run diagnostics") }
        root.diag.sortedBy { it.name }.forEach { d ->
            val c = when (d.status) { DiagStatus.PASS -> green; DiagStatus.FAIL -> red; DiagStatus.INFO -> Gold; DiagStatus.SKIP -> Muted }
            Text("${d.status.name}  ${d.name}", color = c, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            Text(d.detail, color = Muted, fontSize = 12.sp)
        }
    }
}

/** Capture backend selection and live capture health (root is primary; MediaProjection is optional). */
@Composable
fun CapturePanel(
    cap: CaptureStatus, root: RootUi, settings: Settings, running: Boolean,
    onBackend: (String) -> Unit, onInterval: (Long) -> Unit, onCheckRoot: () -> Unit,
) {
    val green = Color(0xFF4ADE80)
    val red = Color(0xFFF87171)
    val isRoot = settings.captureBackend == "root"
    val rs = if (cap.state == CaptureState.STOPPED) root.rootStatus else cap.rootStatus
    Panel("Screen capture") {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (isRoot) Button(onClick = {}, enabled = !running) { Text("Root (primary)") }
            else OutlinedButton(onClick = { onBackend("root") }, enabled = !running) { Text("Root (primary)") }
            if (!isRoot) Button(onClick = {}, enabled = !running) { Text("MediaProjection") }
            else OutlinedButton(onClick = { onBackend("projection") }, enabled = !running) { Text("MediaProjection") }
        }
        Text(
            if (isRoot) "Root capture does not use MediaProjection, so it keeps working alongside other apps such as Macrorify."
            else "MediaProjection can be stopped by other apps that start their own screen capture. It is never used automatically if root capture fails.",
            color = Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp),
        )
        if (isRoot) {
            Info("Root permission", rs.state.name.replace('_', ' ') + " - " + rs.detail)
            Info(
                "Capture status",
                cap.state.name.lowercase().replaceFirstChar { it.uppercase() } + ": " + cap.message,
            )
            Row(Modifier.fillMaxWidth()) {
                Stat("FPS", "%.1f".format(cap.fps), Modifier.weight(1f))
                Stat("Frames", cap.frames.toString(), Modifier.weight(1f))
                Stat("Failures", cap.failures.toString(), Modifier.weight(1f))
            }
            if (cap.mode.isNotBlank()) Text("Mode: ${cap.mode}", color = Muted, fontSize = 12.sp)
            if (cap.state == CaptureState.FAILED || rs.state == RootState.NO_SU || rs.state == RootState.DENIED) {
                Text("Root is not available to Crown Cheats. Grant root to this app in VMOS, then press Check root.", color = red, fontSize = 12.sp)
            }
            Text("Screenshot interval: ${settings.frameIntervalMs} ms", Modifier.padding(top = 8.dp), color = Muted, fontSize = 12.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(200L, 300L, 500L, 1000L).forEach { ms ->
                    val pad = androidx.compose.foundation.layout.PaddingValues(horizontal = 10.dp)
                    if (ms == settings.frameIntervalMs) Button(onClick = { onInterval(ms) }, contentPadding = pad) { Text("$ms") }
                    else OutlinedButton(onClick = { onInterval(ms) }, contentPadding = pad) { Text("$ms") }
                }
            }
            if (!running) OutlinedButton(onClick = onCheckRoot, Modifier.padding(top = 8.dp)) { Text("Check root") }
        }
    }
}
