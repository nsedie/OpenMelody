package dev.openmelody

import android.content.Intent
import android.provider.OpenableColumns
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.openmelody.dsp.*
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.round
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun SoundScreen(controller: DspController, hardware: @Composable (List<Float>) -> Unit = {}) {
    val state by controller.state.collectAsState()
    val s = state.settings
    val response = remember(s.profile, s.bass, s.treble, s.autoHeadroom, s.correction) { Response(s) }
    var leftEar by rememberSaveable { mutableStateOf(true) }
    val primary = MaterialTheme.colorScheme.primary
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 40.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Sound", Modifier.weight(1f), fontSize = 30.sp, fontWeight = FontWeight.Bold)
            Box(Modifier.size(7.dp).background(if (state.active) primary else MaterialTheme.colorScheme.outline, CircleShape))
            Spacer(Modifier.width(8.dp))
            Text(
                when {
                    state.active -> "Processing"
                    s.enabled -> "Standby"
                    else -> "Bypassed"
                },
                style = MaterialTheme.typography.labelLarge,
                color = if (state.active) primary else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        SoundCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("PHONE EQ", style = MaterialTheme.typography.labelMedium, color = primary, letterSpacing = 1.5.sp)
                    Spacer(Modifier.height(5.dp))
                    Text(s.profile.name, fontWeight = FontWeight.SemiBold, fontSize = 19.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                Spacer(Modifier.width(10.dp))
                Switch(
                    checked = s.enabled,
                    onCheckedChange = {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        controller.toggle()
                    },
                    modifier = Modifier.semantics { contentDescription = "Enable EQ on the earbuds" },
                )
            }
            SoundNote(state.status)
            ResponseGraph(response, s.enabled, leftEar.takeIf { s.correction.enabled })
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(false to "A   Bypass", true to "B   EQ on").forEach { (enabled, title) ->
                    Surface(
                        onClick = { controller.edit { it.copy(enabled = enabled) } },
                        shape = RoundedCornerShape(14.dp),
                        color = if (s.enabled == enabled) primary else MaterialTheme.colorScheme.surfaceContainerHighest,
                        contentColor = if (s.enabled == enabled) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    ) {
                        Box(Modifier.defaultMinSize(minHeight = 46.dp), contentAlignment = Alignment.Center) {
                            Text(title, style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }
            }
        }
        SoundCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SoundHeading("Tone", Modifier.weight(1f))
                TextButton(onClick = { controller.edit { it.copy(bass = 0f, treble = 0f) } }) {
                    Text("Reset trims")
                }
            }
            SoundSlider("Bass trim", s.bass, -6f..12f, db(s.bass)) { v -> controller.edit { it.copy(bass = v) } }
            SoundSlider("Treble trim", s.treble, -6f..12f, db(s.treble)) { v -> controller.edit { it.copy(treble = v) } }
            SoundNote("The shelves start at 105 Hz and 8 kHz. Turn off BassWave when using AutoEq to avoid doubling the bass boost.")
        }
        hardware(remember(response) { response.mirror() })
        SoundCard {
            SoundHeading("Dynamics")
            SettingSwitch("Auto-preamp", s.autoHeadroom, "Reduces gain to leave room for EQ peaks.") { v ->
                controller.edit { it.copy(autoHeadroom = v) }
            }
            SoundNote("Profile " + db(s.profile.preamp.toFloat()) + "    ·    Applied preamp " + db(response.preamp.toFloat()))
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            SoundSlider("Limiter", s.ceiling, -6f..-0.5f, db(s.ceiling) + "FS") { v ->
                controller.edit { it.copy(ceiling = v) }
            }
            SettingSwitch("Night mode", s.night, "Compresses loud passages in three bands.") { v ->
                controller.edit { it.copy(night = v) }
            }
        }
        SoundCard {
            SoundHeading("Stereo")
            val direction = if (s.balance < 0) "Left" else "Right"
            SoundSlider(
                "Balance", s.balance, -1f..1f,
                if (s.balance == 0f) "Center" else direction + " " + (abs(s.balance) * 100).roundToInt() + "%",
                scale = 100f,
            ) { v -> controller.edit { it.copy(balance = v) } }
            SettingSwitch("Subtle virtualizer", s.spatial, "Adds space on supported audio outputs.") { v ->
                controller.edit { it.copy(spatial = v) }
            }
            TextButton(
                onClick = {
                    runCatching { context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }.onFailure {
                        Toast.makeText(context, "Open Accessibility in Android settings", Toast.LENGTH_SHORT).show()
                    }
                },
            ) {
                Text("Mono audio in Accessibility")
                Spacer(Modifier.width(8.dp))
                Icon(Icons.AutoMirrored.Rounded.OpenInNew, null, Modifier.size(17.dp))
            }
            SoundNote("Android controls mono for all apps. On Samsung, open Hearing enhancements.")
        }
        SoundCard {
            SettingSwitch("Per-ear EQ", s.correction.enabled, "Adjust six frequencies for each ear on this phone.") { v ->
                controller.edit { it.copy(correction = it.correction.copy(enabled = v)) }
            }
            if (s.correction.enabled) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    FilterChip(leftEar, { leftEar = true }, { Text("Left") })
                    FilterChip(!leftEar, { leftEar = false }, { Text("Right") })
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = {
                        controller.edit { it.copy(correction = EarCorrection(enabled = true)) }
                    }) { Text("Reset both") }
                }
                val gains = if (leftEar) s.correction.left else s.correction.right
                EarCorrection.centers.forEachIndexed { i, hz ->
                    SoundSlider(hz.toString() + " Hz", gains[i], -6f..6f, db(gains[i]), scale = 2f) { v ->
                        controller.edit { prev ->
                            val current = if (leftEar) prev.correction.left else prev.correction.right
                            val updated = current.toMutableList().also { it[i] = v }
                            prev.copy(correction = if (leftEar) prev.correction.copy(left = updated)
                                else prev.correction.copy(right = updated))
                        }
                    }
                }
                SoundNote("The graph shows the selected ear. This manual adjustment stays out of file exports and the hardware mirror.")
            }
        }
        SoundCard {
            SoundHeading("Audio sessions")
            SettingSwitch("Legacy global mode", s.global, "Apply to session 0 instead of individual players.") { v ->
                controller.edit { it.copy(global = v) }
            }
            SoundNote(
                if (s.global) "Some devices block global processing. Direct and offloaded playback can bypass the EQ."
                else "Players need to announce their session. Restart playback after connecting. Processing stops when media moves off these buds."
            )
            if (state.possibleConflicts.isNotEmpty()) {
                Text("Also available   " + state.possibleConflicts.joinToString(), color = primary, style = MaterialTheme.typography.labelLarge)
            }
            SoundNote("If enabled, turn off Wavelet, Samsung Dolby Atmos, Adapt sound, Dirac and other EQs before comparing. Android can hide their active status.")
        }
        SoundCard {
            SoundHeading("Profile files")
            ProfileActions(controller, s.profile)
            SoundNote("Files include the profile EQ and preamp. Trims and dynamics stay on this phone.")
        }
    }
}

@Composable
private fun SoundCard(content: @Composable ColumnScope.() -> Unit) {
    Surface(
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
    }
}

@Composable
private fun SoundHeading(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier, fontSize = 19.sp, fontWeight = FontWeight.SemiBold)
}

@Composable
private fun SoundNote(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun SettingSwitch(title: String, checked: Boolean, note: String, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.Medium)
            Spacer(Modifier.height(4.dp))
            SoundNote(note)
        }
        Spacer(Modifier.width(10.dp))
        Switch(checked, change, Modifier.semantics { contentDescription = title })
    }
}

@Composable
private fun SoundSlider(
    title: String, value: Float, bounds: ClosedFloatingPointRange<Float>,
    label: String, scale: Float = 10f, change: (Float) -> Unit,
) {
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f), fontWeight = FontWeight.Medium)
            Text(label, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
        }
        Slider(
            value = value, valueRange = bounds, onValueChange = { change(round(it * scale) / scale) },
            modifier = Modifier.semantics { contentDescription = title },
        )
    }
}

@Composable
private fun ResponseGraph(response: Response, enabled: Boolean, left: Boolean?) {
    val colors = MaterialTheme.colorScheme
    val stroke = if (enabled) colors.primary else colors.outline
    val points = remember(response, left) { List(257) { response.gain(frequencyAt(it / 256f), left).toFloat() } }
    val range = remember(points) { maxOf(12f, ceil(points.maxOf { abs(it) } / 6f) * 6f) }
    var cursor by rememberSaveable { mutableFloatStateOf(0.681f) }
    val hz = frequencyAt(cursor)
    val reading = hz.roundToInt().toString() + " Hz    " + db(response.gain(hz, left).toFloat())
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                when (left) { true -> "Left EQ"; false -> "Right EQ"; null -> "EQ curve" },
                Modifier.weight(1f), style = MaterialTheme.typography.labelLarge,
            )
            Text(reading, style = MaterialTheme.typography.labelLarge, color = stroke)
        }
        Canvas(
            Modifier.fillMaxWidth().height(142.dp)
                .semantics {
                    contentDescription = "EQ response before preamp. " + reading
                    progressBarRangeInfo = ProgressBarRangeInfo(cursor, 0f..1f)
                    setProgress { cursor = it.coerceIn(0f, 1f); true }
                }
                .pointerInput(Unit) {
                    detectTapGestures { cursor = (it.x / size.width).coerceIn(0f, 1f) }
                }
                .pointerInput(Unit) {
                    detectHorizontalDragGestures { change, _ ->
                        change.consume()
                        cursor = (change.position.x / size.width).coerceIn(0f, 1f)
                    }
                },
        ) {
            val w = size.width
            val h = size.height
            fun y(db: Float) = h / 2 - db / range * (h / 2 - 5.dp.toPx())
            val line = colors.onSurface.copy(alpha = 0.1f)
            for (i in 0..3) {
                val x = w * i / 3
                drawLine(line, Offset(x, 0f), Offset(x, h))
            }
            for (i in -2..2) {
                val y = y(range * i / 2)
                drawLine(if (i == 0) colors.onSurface.copy(alpha = 0.3f) else line, Offset(0f, y), Offset(w, y))
            }
            val path = Path().apply {
                moveTo(0f, y(points.first()))
                for (i in 1..points.lastIndex) lineTo(w * i / points.lastIndex, y(points[i]))
            }
            val shade = Path().apply {
                addPath(path)
                lineTo(w, h)
                lineTo(0f, h)
                close()
            }
            drawPath(shade, Brush.verticalGradient(listOf(stroke.copy(alpha = 0.30f), stroke.copy(alpha = 0.01f))))
            drawPath(path, stroke, style = Stroke(width = 2.3.dp.toPx()))
            val x = cursor * w
            val point = Offset(x, y(response.gain(hz, left).toFloat()))
            drawLine(stroke.copy(alpha = 0.45f), Offset(x, 0f), Offset(x, h), 1.dp.toPx())
            drawCircle(stroke.copy(alpha = 0.18f), 10.dp.toPx(), point)
            drawCircle(stroke, 5.dp.toPx(), point)
            drawCircle(colors.surfaceContainer, 2.dp.toPx(), point)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            listOf("20 Hz", "200", "2k", "20k").forEach { SoundNote(it) }
        }
        SoundNote("Drag to inspect  ·  ±" + range.toInt() + " dB before preamp")
    }
}

private fun db(value: Float) = "%+.1f dB".format(Locale.US, value)

@Composable
private fun ProfileActions(controller: DspController, profile: Profile) {
    val context = LocalContext.current
    val resolver = context.contentResolver
    val scope = rememberCoroutineScope()
    var message by remember { mutableStateOf("") }
    var exportGraphic by rememberSaveable { mutableStateOf(false) }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    val text = requireNotNull(resolver.openInputStream(uri)) { "Unable to open this file" }.use { it.boundedText() }
                    val name = runCatching {
                        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                            if (it.moveToFirst()) it.getString(0)?.substringBeforeLast('.') else null
                        }
                    }.getOrNull()?.filterNot { it.isISOControl() }
                    ProfileFiles.parse(text, name ?: "Imported EQ")
                }
            }.onSuccess { loaded ->
                controller.edit { it.copy(profile = loaded) }
                message = "Profile loaded"
            }.onFailure { message = (it as? IllegalArgumentException)?.message ?: "Could not read this profile" }
        }
    }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri != null) scope.launch {
            message = runCatching {
                withContext(Dispatchers.IO) {
                    val text = if (exportGraphic) ProfileFiles.graphic(profile) else ProfileFiles.apo(profile)
                    requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(text.toByteArray()) }
                }
                "Profile exported"
            }.getOrDefault("Could not save this profile")
        }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilledTonalButton(onClick = { open.launch(arrayOf("text/*", "application/octet-stream")) }) {
            Icon(Icons.Rounded.FileOpen, null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("Import")
        }
        if (profile != Profile.elite) {
            TextButton(onClick = { controller.edit { it.copy(profile = Profile.elite) }; message = "Elite restored" }) {
                Text("Restore Elite")
            }
        }
    }
    for ((graphic, title) in listOf(false to "Export Equalizer APO", true to "Export Wavelet · 127 bands")) {
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                .clickable {
                    exportGraphic = graphic
                    save.launch(if (graphic) "OpenMelody GraphicEQ.txt" else "OpenMelody APO.txt")
                }.padding(vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            Icon(Icons.Rounded.SaveAlt, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
        }
    }
    if (message.isNotBlank()) SoundNote(message)
}

private fun InputStream.boundedText(): String {
    val bytes = ByteArrayOutputStream()
    val buffer = ByteArray(4096)
    while (true) {
        val n = read(buffer)
        if (n == -1) break
        require(bytes.size() + n <= ProfileFiles.limit) { "Choose a text profile under 128 KB" }
        bytes.write(buffer, 0, n)
    }
    return bytes.toString("UTF-8")
}
