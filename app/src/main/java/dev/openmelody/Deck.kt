package dev.openmelody

import androidx.core.content.edit

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import dev.openmelody.protocol.*
import dev.openmelody.transport.*
import java.text.DateFormat
import java.util.Date
import kotlin.math.roundToInt

private fun Wear.label() = when (this) {
    Wear.OUT -> "Out"
    Wear.IN_CASE -> "In case"
    Wear.IN_EAR -> "In ear"
    Wear.UNKNOWN -> "Unknown"
}
fun time(value: Long) = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(value))

@Composable
fun Deck(app: MelodyApp,session: Session,s: BudsState,connect: () -> Unit,touch: () -> Unit,sound: () -> Unit) {
    val codec by app.codec.collectAsState()
    val dsp by app.dsp.state.collectAsState()
    val colors = MaterialTheme.colorScheme
    Page("Nord Buds 3 Pro") {
        if (!session.demo && s.message.isNotBlank()) {
            Text(s.message,style = MaterialTheme.typography.bodyMedium,color = colors.primary)
        }
        if (!s.connected) {
            Panel(if (s.connecting) "Connecting…" else "Disconnected") {
                Note(if (s.connecting) "Opening the control link. Keep the earbuds awake."
                    else "Pair Nord Buds 3 Pro in your phone’s Bluetooth settings, then choose your earbuds here.")
                if (s.connecting) LinearProgressIndicator(Modifier.fillMaxWidth())
                Button(connect) { Text("Choose connection") }
            }
            return@Page
        }
        Column(Modifier.fillMaxWidth().background(
            Brush.verticalGradient(listOf(colors.primaryContainer,colors.surfaceContainer)), RoundedCornerShape(28.dp)
        ).padding(16.dp),verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(if (session.demo) "SIMULATED  •  064414" else "CONNECTED  •  064414",
                    fontWeight = FontWeight.Bold,fontSize = 11.sp,letterSpacing = 1.sp,color = colors.primary,modifier = Modifier.weight(1f))
                if (!session.demo) Text(codec ?: "Codec unknown",
                    Modifier.background(Color.Black.copy(alpha = .26f),RoundedCornerShape(50)).padding(horizontal = 10.dp,vertical = 5.dp),
                    style = MaterialTheme.typography.labelMedium)
            }
            Row(Modifier.fillMaxWidth(),horizontalArrangement = Arrangement.SpaceEvenly) {
                Level(0,"Left",s.left,s.left.wear.label())
                Level(1,"Case",s.case,s.caseSeen?.let { "Seen ${time(it)}" } ?: "No reading")
                Level(2,"Right",s.right,s.right.wear.label())
            }
            HorizontalDivider(color = colors.outlineVariant)
            val battery = listOfNotNull(s.left.battery,s.right.battery).minOrNull()
            val anc = s.anc
            if (battery != null && anc != null) {
                val off = anc == Anc.OFF
                val minutes = (battery * (if (off) 720 else 330) / 100)
                val total = minutes + ((s.case.battery ?: 0) * (if (off) 1920 else 870) / 100)
                Text("≈ ${minutes / 60}h ${minutes % 60}m left" +
                    (if (s.case.battery != null) "   ·   ${total / 60}h ${total % 60}m with case" else ""),
                    style = MaterialTheme.typography.bodyMedium,modifier = Modifier.align(Alignment.CenterHorizontally))
            } else Note("Playtime estimate needs battery and ANC readings.")
        }
        if (session.demo) OutlinedButton(connect,Modifier.fillMaxWidth()) { Text("Connect your earbuds") }
        Panel("Noise control") {
            if (s.ancModes.isEmpty()) Note("No supported modes reported.")
            else {
                val basic = listOf(Anc.OFF,Anc.ANC,Anc.TRANSPARENCY).filter { it in s.ancModes }
                val extra = s.ancModes.filterNot { it in basic }
                val selected = if (s.anc in extra) Anc.ANC else s.anc
                Row(Modifier.fillMaxWidth(),horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    basic.forEach { mode ->
                        Surface(onClick = { app.command(mode.name) },modifier = Modifier.weight(1f),
                            color = if (selected == mode) colors.primary else colors.surfaceContainerHigh,shape = RoundedCornerShape(17.dp)) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally,
                                modifier = Modifier.padding(vertical = 13.dp),verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Icon(when (mode) {
                                    Anc.OFF -> Icons.Rounded.Block
                                    Anc.ANC -> Icons.Rounded.GraphicEq
                                    else -> Icons.Rounded.Hearing
                                },null)
                                Text(mode.label(),fontSize = 11.sp,fontWeight = FontWeight.Medium)
                            }
                        }
                    }
                }
                if (extra.isNotEmpty()) Options(extra,s.anc,{ it.label() }) { app.send("ANC level") { setAnc(it) } }
                var cycleVisible by remember { mutableStateOf(false) }
                val cycle by app.cycle.collectAsState()
                TextButton({ cycleVisible = !cycleVisible }) { Text("Cycle · " + cycle.joinToString(" → ") { it.label() }) }
                if (cycleVisible) {
                    Note("Keep at least two modes. Changes apply to OpenMelody’s cycle actions.")
                    s.ancModes.forEach { mode ->
                        Setting(mode.label(),mode in cycle,mode !in cycle || cycle.size > 2) {
                            val next = if (it) cycle + mode else cycle - mode
                            app.cycle.value = next
                            app.prefs.edit { putString("cycle",next.joinToString(",") { m -> m.name }) }
                        }
                    }
                }
            }
        }
        Surface(shape = RoundedCornerShape(24.dp),color = colors.surfaceContainer) {
            Column {
                val hold = s.mappings[Key(Side.RIGHT,Slot.HOLD)]
                Shortcut("Right touch & hold",hold?.name?.replace('_',' ')?.lowercase()?.replaceFirstChar { it.uppercase() }
                    ?: "Inspect touch slots",true,touch)
                HorizontalDivider(color = colors.outlineVariant,modifier = Modifier.padding(horizontal = 18.dp))
                Shortcut(dsp.settings.profile.name,dsp.status,false,sound)
            }
        }
        Panel("Connection & sensors") {
            Setting("Game mode",s.game) { app.command("GAME") }
            Setting("Wear detection",s.wearDetection) { app.send("Wear detection") { setWearDetection(it) } }
            Setting("Dual connection",s.dual) { app.command("DUAL") }
            if (s.dual == true) {
                if (s.peers.isEmpty()) Note("No paired list reported.")
                s.peers.forEachIndexed { index,peer ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(peer.name,Modifier.weight(1f))
                        if (peer.current) Note("This phone")
                        else if (s.canManagePeers) TextButton({ app.send("Switch peer") { setPeer(index,!peer.connected) } }) {
                            Text(if (peer.connected) "Disconnect" else "Connect")
                        } else Note(if (peer.connected) "Connected" else "Paired")
                    }
                }
            }
            s.prompt?.let { Steps("Prompt",it,1..10) { app.send("Prompt volume") { setPrompt(it) } } }
        }
        val history by remember(session) { app.store.dao.history(if (session.demo) "Mock" else "064414") }.collectAsState(emptyList())
        Panel("Battery history") {
            if (history.size < 2) Note("Readings appear here as battery levels change.")
            else {
                val points = history.asReversed()
                Canvas(Modifier.fillMaxWidth().height(95.dp)) {
                    for (i in 0..4) drawLine(colors.outlineVariant,Offset(0f,i * size.height/4),Offset(size.width,i * size.height/4))
                    val span = (points.last().time - points.first().time).coerceAtLeast(1)
                    fun plot(line: Color, read: (dev.openmelody.data.Sample) -> Int?) {
                        var previous: Offset? = null
                        for (point in points) {
                            val value = read(point) ?: continue
                            val pos = Offset(size.width * (point.time-points.first().time) / span,size.height * (100-value) / 100)
                            previous?.let { drawLine(line,it,pos,2.dp.toPx(),StrokeCap.Round) }
                            previous = pos
                        }
                    }
                    plot(colors.primary) { it.l }
                    plot(colors.secondary) { it.r }
                    plot(Color(0xFFFFCE90)) { it.box }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Left",color = colors.primary)
                    Text("Right",color = colors.secondary)
                    Text("Case",color = Color(0xFFFFCE90))
                }
                Note("${time(points.first().time)} – ${time(points.last().time)} · 0–100%")
            }
        }
    }
}

@Composable
private fun Shortcut(title: String,sub: String,touch: Boolean,action: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = action).padding(18.dp),
        verticalAlignment = Alignment.CenterVertically,horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Icon(if (touch) Icons.Rounded.TouchApp else Icons.Rounded.Equalizer,null,tint = MaterialTheme.colorScheme.primary)
        Column(Modifier.weight(1f)) { Text(title,fontWeight = FontWeight.Medium); Note(sub) }
        Icon(Icons.Rounded.ChevronRight,null)
    }
}

@Composable
private fun RowScope.Level(index: Int,label: String,bud: Bud,status: String) {
    val colors = MaterialTheme.colorScheme
    Column(Modifier.weight(1f),horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Canvas(Modifier.fillMaxWidth(.9f).aspectRatio(1f)) {
            val ring = if ((bud.battery ?: 100) <= 20) Color(0xFFFFB480) else colors.primary
            val w = size.minDimension
            val stroke = Stroke(3.dp.toPx(),cap = StrokeCap.Round)
            drawCircle(Color.White.copy(.11f),style = stroke)
            drawArc(ring,-90f,3.6f*(bud.battery ?: 0),false,style = stroke)
            val pearl = Brush.linearGradient(listOf(Color.White,Color(0xFFBFC2DB),Color(0xFF686D92)),
                Offset(.3f*w,.28f*w),Offset(.7f*w,.76f*w))
            val ink = Color(0xFF161623)
            if (index == 1) {
                drawRoundRect(pearl,Offset(w*.18f,w*.31f),Size(.64f*w,.4f*w),CornerRadius(.17f*w))
                drawLine(ink,Offset(.19f*w,.48f*w),Offset(.81f*w,.48f*w),.014f*w)
                drawCircle(Color(0xFFA5FFD7),w*.022f,Offset(w*.5f,w*.565f))
            } else scale(if (index == 0) 1f else -1f,1f) {
                rotate(18f) {
                    drawRoundRect(Color(0xFF8388A5),Offset(w*.48f,w*.255f),Size(.24f*w,.2f*w),CornerRadius(.075f*w))
                    drawOval(ink,Offset(.655f*w,.28f*w),Size(.06f*w,.15f*w))
                    drawOval(pearl,Offset(w*.315f,w*.19f),Size(w*.32f,w*.365f))
                    drawRoundRect(pearl,Offset(.33f*w,.295f*w),Size(.185f*w,.5f*w),CornerRadius(.09f*w))
                    drawCircle(ink,w*.02f,Offset(.421f*w,.372f*w))
                    drawLine(ink,Offset(.395f*w,.724f*w),Offset(.45f*w,.724f*w),.018f*w,StrokeCap.Round)
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (bud.charging) Icon(Icons.Rounded.Bolt,"Charging",Modifier.size(16.dp),tint = colors.secondary)
            Text(pct(bud.battery),fontSize = 20.sp,fontWeight = FontWeight.Bold)
        }
        Text(label,style = MaterialTheme.typography.labelLarge)
        Text(status,style = MaterialTheme.typography.labelSmall,color = colors.onSurfaceVariant)
    }
}

@Composable
fun Hardware(app: MelodyApp,s: BudsState,gains: List<Float>) {
    Panel("On-bud sound") {
        val range = s.bassRange
        if (range != null && s.connected) {
            Setting("BassWave™ 2.0",s.bass != null) { app.send("BassWave") { setBass(if (it) 0 else null) } }
            s.bass?.let { Steps("Level",it,range) { app.send("BassWave") { setBass(it) } } }
            Note("Stacking BassWave and AutoEq can make bass too strong.")
            OutlinedButton({ app.send("Neutralize bass") { setBass(null) } }) { Text("Neutralize Hardware Bass") }
        } else Note("BassWave control unavailable on this connection.")
        if (s.presets.isNotEmpty()) {
            Text("Sound Master EQ",fontWeight = FontWeight.Medium)
            Options(s.presets.keys.toList(),s.preset,{ s.presets[it] ?: "Preset" }) {
                app.send("Sound Master") { setPreset(it) }
            }
        }
        if (s.canEq && s.connected) {
            var values by remember(s.eq) { mutableStateOf(s.eq.takeIf { it.size==6 } ?: List(6) { 0 }) }
            listOf("62 Hz","250","1k","4k","8k","16k").forEachIndexed { i,freq ->
                Steps(freq,values[i],-6..6) { v -> values = values.toMutableList().apply { set(i,v) } }
            }
            Button({ app.send("Hardware EQ") { setEq(values) } }) { Text("Write custom EQ") }
            Note("Mirroring stores a coarse curve on the buds. Bypass phone EQ afterwards to avoid doubling it.")
            OutlinedButton({ app.send("Mirror EQ") { setEq(gains.map { it.roundToInt() }) } }) { Text("Mirror 6-band approximation to buds") }
        } else Note("Hardware EQ writes need a supported Classic session.")
        s.spatial?.let { Setting("3D audio · Experimental",it,s.connected) { app.send("3D audio") { setSpatial(it) } } }
        Note("Golden Sound · " + when (s.goldenSound) { true -> "On"; false -> "Off"; null -> "No Audio ID reported" })
    }
}
