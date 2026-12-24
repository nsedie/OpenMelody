package dev.openmelody

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.createBitmap
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalSize
import androidx.glance.action.ActionParameters
import androidx.glance.action.actionParametersOf
import androidx.glance.action.actionStartActivity
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.appWidgetBackground
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.updateAll
import androidx.glance.background
import androidx.glance.layout.*
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import dev.openmelody.protocol.Anc
import dev.openmelody.transport.Bud
import dev.openmelody.transport.BudsState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class CompactReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget = CompactWidget()
}

class DeckReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget = DeckWidget()
}

class CompactWidget : BudsWidget(false)
class DeckWidget : BudsWidget(true)

abstract class BudsWidget(private val showButtons: Boolean) : GlanceAppWidget() {
    override val sizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val app = context.melody
        provideContent {
            val session by app.session.collectAsState()
            val state by session.buds.state.collectAsState()
            WidgetContent(state, session.demo, showButtons)
        }
    }
}

fun MelodyApp.refreshWidgets() {
    scope.launch {
        runCatching { CompactWidget().updateAll(this@refreshWidgets) }
        runCatching { DeckWidget().updateAll(this@refreshWidgets) }
    }
}

private val widgetCommand = ActionParameters.Key<String>("command")
private val widgetSimulated = ActionParameters.Key<Boolean>("simulated")

class NoiseShortcut : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        withContext(Dispatchers.Main.immediate) {
            val app = context.melody
            val session = app.session.value
            val command = parameters[widgetCommand]
            if (session.buds.state.value.connected && parameters[widgetSimulated] == session.demo &&
                (command == "CYCLE" || command == "TRANSPARENCY")
            ) {
                app.command(command)
            } else {
                app.refreshWidgets()
            }
        }
    }
}

private val panel = Color(0xFF101017)
private val lavender = Color(0xFFBCC2FF)
private val white = Color(0xFFF4F3FF)
private val dim = Color(0xFFB4B4C6)

@Composable
private fun WidgetContent(state: BudsState, demo: Boolean, deck: Boolean) {
    val width = LocalSize.current.width
    val height = LocalSize.current.height
    val buttons = deck && state.connected && width >= 210.dp
    val batteryWidth = if (buttons) (width - 22.dp) * 0.52f else width - 16.dp
    val diameter = minOf(batteryWidth / 3f - 2.dp, height - 68.dp, 60.dp).coerceAtLeast(22.dp)
    val open = actionStartActivity<MainActivity>()
    val mode = when (val anc = state.anc) {
        Anc.ANC -> "ANC on"
        Anc.OFF -> "ANC off"
        Anc.TRANSPARENCY -> "Transparency"
        null -> "Open app"
        else -> "ANC · ${anc.name.lowercase().replaceFirstChar { it.uppercase() }}"
    }
    Row(
        modifier = GlanceModifier.fillMaxSize().appWidgetBackground().cornerRadius(24.dp)
            .background(panel).padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Column(
            modifier = GlanceModifier.width(batteryWidth).fillMaxHeight().clickable(open),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (!state.connected) {
                WidgetText("OpenMelody", white, 13, true)
                Spacer(GlanceModifier.height(6.dp))
                WidgetText(if (state.connecting) "Connecting…" else "Tap to connect", lavender, 11)
            } else {
                WidgetText(if (demo) "Mock" else "Nord 3 Pro", white, 13, true)
                Spacer(GlanceModifier.height(4.dp))
                Row(GlanceModifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                    BatteryRing("L", state.left, diameter)
                    BatteryRing("R", state.right, diameter)
                    BatteryRing("Case", state.case, diameter)
                }
                Spacer(GlanceModifier.height(4.dp))
                WidgetText(mode, lavender, if (batteryWidth < 105.dp) 10 else 12)
            }
        }
        if (buttons) {
            Spacer(GlanceModifier.width(6.dp))
            Column(GlanceModifier.defaultWeight(), horizontalAlignment = Alignment.CenterHorizontally) {
                NoiseButton("Cycle ANC", "CYCLE", demo, state.ancModes.size >= 2, false)
                Spacer(GlanceModifier.height(6.dp))
                NoiseButton("Transparency", "TRANSPARENCY", demo,
                    Anc.TRANSPARENCY in state.ancModes, state.anc == Anc.TRANSPARENCY)
            }
        }
    }
}

@Composable
private fun NoiseButton(label: String, command: String, demo: Boolean, enabled: Boolean, selected: Boolean) {
    val action = actionRunCallback<NoiseShortcut>(actionParametersOf(
        widgetCommand to command, widgetSimulated to demo
    ))
    val button = GlanceModifier.fillMaxWidth().height(46.dp).cornerRadius(22.dp)
        .background(if (selected) lavender else Color(0xFF292939))
    Box(modifier = if (enabled) button.clickable(action) else button, contentAlignment = Alignment.Center) {
        WidgetText(label, if (!enabled) dim else if (selected) panel else white, 12, true)
    }
}

@Composable
private fun WidgetText(text: String, color: Color, size: Int, bold: Boolean = false) {
    Text(
        text, maxLines = 1, style = TextStyle(
            color = ColorProvider(color),
            fontSize = size.sp,
            fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal
        )
    )
}

@Composable
private fun BatteryRing(label: String, bud: Bud, diameter: Dp) {
    val percent = bud.battery?.takeIf { it in 0..100 }
    val bitmap = remember(percent, bud.charging) { ringBitmap(percent, bud.charging) }
    val readout = percent?.let { "$it percent" } ?: "unknown"
    Column(GlanceModifier.width(diameter + 2.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Image(
            provider = ImageProvider(bitmap),
            contentDescription = "$label, $readout" + if (bud.charging) ", charging" else "",
            modifier = GlanceModifier.size(diameter)
        )
        WidgetText(label, dim, 10)
    }
}

/** Keep the three ARGB bitmaps below 200 KiB together, independent of display density. */
private fun ringBitmap(percent: Int?, charging: Boolean): Bitmap {
    val bitmap = createBitmap(128, 128)
    val canvas = Canvas(bitmap)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = 10f
        color = 0xFF373748.toInt()
    }
    canvas.drawCircle(64f, 64f, 57f, paint)
    paint.color = when {
        charging -> 0xFF84E1CB
        percent != null && percent <= 20 -> 0xFFFFAC94
        else -> 0xFFBCC2FF
    }.toInt()
    if (percent != null && percent > 0) {
        canvas.drawArc(7f, 7f, 121f, 121f, -90f, 3.6f * percent, false, paint)
    }
    paint.style = Paint.Style.FILL
    paint.textAlign = Paint.Align.CENTER
    paint.typeface = Typeface.DEFAULT_BOLD
    paint.textSize = if (percent == 100) 30f else 37f
    paint.color = 0xFFF4F3FF.toInt()
    val text = percent?.let { "$it%" } ?: "–"
    canvas.drawText(text, 64f, 64f - (paint.ascent() + paint.descent()) / 2, paint)
    return bitmap
}
