package dev.openmelody

import androidx.core.content.edit

import android.Manifest
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import dev.openmelody.data.*
import dev.openmelody.dsp.DspSettings
import dev.openmelody.protocol.Wear
import dev.openmelody.transport.BudsState
import kotlinx.coroutines.*
import java.util.UUID

@Composable
fun Tools(app: MelodyApp,session: Session,s: BudsState,dynamic: Boolean,setDynamic: (Boolean) -> Unit) {
    var section by rememberSaveable { mutableStateOf("Utilities") }
    Page("Tools") {
        Options(listOf("Utilities","Rules","Library","Settings"),section,{ it }) { section = it }
        when (section) {
            "Utilities" -> {
                FindAndFit(app,session,s)
                Focus(app)
            }
            "Library" -> Library(app)
            "Rules" -> Automations(app)
            else -> Preferences(app,dynamic,setDynamic)
        }
    }
}

@Composable
private fun FindAndFit(app: MelodyApp,session: Session,s: BudsState) {
    val out = s.left.wear == Wear.OUT && s.right.wear == Wear.OUT
    val worn = s.left.wear == Wear.IN_EAR && s.right.wear == Wear.IN_EAR
    val ringing by app.ringing.collectAsState()
    var warning by remember { mutableStateOf(false) }
    Panel("Find my earbuds") {
        Note(when {
            session.demo -> "Mock simulates ringing silently. In Lab, set both buds to Out."
            !s.canFind -> "Find is unavailable on this connection."
            else -> "Remove both earbuds before ringing. Both must report Out. Tone and volume are controlled by firmware."
        })
        if (ringing || s.ringing) Button({ app.stopFind(); if (!ringing) app.send("Stop ringing") { find(false) } }) { Text("Stop ringing") }
        else Button({ warning = true },enabled = s.connected && s.canFind && out) { Text("Ring both · 8 seconds") }
        if (warning) AlertDialog(onDismissRequest = { warning = false },
            title = { Text("Keep both buds away from ears") },
            text = { Text("The find tone may be very loud. Keep the buds out until the sound has stopped, especially if Bluetooth disconnects.") },
            confirmButton = { TextButton({ warning = false; app.find() },enabled = out) { Text("Both are out · Ring") } },
            dismissButton = { TextButton({ warning = false }) { Text("Cancel") } })
        val last by app.breadcrumb.collectAsState()
        var locate by remember { mutableStateOf(app.prefs.getBoolean("locate",false)) }
        val ask = rememberLauncherForActivityResult(RequestMultiplePermissions()) {
            locate = app.has(Manifest.permission.ACCESS_COARSE_LOCATION)
            app.prefs.edit { putBoolean("locate",locate) }
        }
        Setting("Last seen location",locate) {
            if (it) ask.launch(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION,Manifest.permission.ACCESS_FINE_LOCATION))
            else {
                locate = false
                app.prefs.edit { putBoolean("locate",false).remove("last") }
                app.breadcrumb.value = null
            }
        }
        Note("On disconnect with the app visible, save a phone location up to 15 minutes old if available. Turning this off clears the local point.")
        last?.let { SelectionContainer { Text(it) } }
    }
    Panel("Earbud fit test") {
        Note(s.fit ?: if (!s.canFit) "No test capability reported." else "Insert both earbuds and pause media before testing.")
        Row {
            Button({ app.send("Fit test") { fitTest(true) } },enabled = s.canFit && s.connected && worn) { Text("Test seal") }
            if (s.canFit) TextButton({ app.send("Stop fit test") { fitTest(false) } },enabled = s.connected) { Text("Stop") }
        }
    }
}

@Composable
private fun Focus(app: MelodyApp) {
    val engine = app.wellness
    val playing by engine.sound.collectAsState()
    val gain by engine.gain.collectAsState()
    val remaining by engine.remaining.collectAsState()
    val volume by engine.volume.collectAsState()
    val cap by engine.cap.collectAsState()
    val high by engine.loudSeconds.collectAsState()
    val session by app.session.collectAsState()
    val state by session.buds.state.collectAsState()
    Panel("Focus sounds") {
        Note("Plays through the current media output, including in Mock. Start at low volume.")
        Options(Noise.entries.toList(),playing,{ it.name }) { engine.play(it) }
        if (playing != null) {
            Slider(gain,{ engine.gain.value = it },valueRange = 0f..1f)
            Button({ engine.stop() }) { Text("Stop sound") }
        }
    }
    Panel("Sleep timer") {
        Note(if (playing != null) "Fade the focus sound over the last 20 seconds."
            else "Fade the media volume over the last 20 seconds, send Pause, then restore the volume. Keep the service running.")
        if (remaining > 0) {
            Text("${remaining / 60}m ${remaining % 60}s",style = MaterialTheme.typography.headlineMedium)
            OutlinedButton({ engine.cancelTimer() }) { Text("Cancel timer") }
        } else if (playing != null || (!session.demo && state.connected)) {
            Options(listOf(5,15,30,60,90),null,{ "$it min" }) { engine.sleep(it) }
        } else Note("Connect earbuds or play a focus sound to set a timer.")
    }
    Panel("Listening levels") {
        Note("With the buds routed, tracks playback time at 70% system volume or higher. This is a volume estimate, not a sound pressure measurement.")
        if (!session.demo && app.serviceRunning) {
            Text("Media $volume%  ·  ${high/60}m ${high%60}s above threshold")
            LinearProgressIndicator(progress = { volume/100f },modifier = Modifier.fillMaxWidth())
        }
        Steps("Cap %",cap,10..100) { engine.cap.value = it; app.prefs.edit { putInt("cap",it) } }
        Note("The cap lowers Android media volume while monitoring. Set to 100% to disable.")
    }
}

@Composable
private fun Automations(app: MelodyApp) {
    val dao = app.store.dao
    val rules by remember { dao.rules() }.collectAsState(emptyList())
    val context = LocalContext.current
    var event by rememberSaveable { mutableStateOf(Backup.events.first()) }
    var command by rememberSaveable { mutableStateOf(Backup.commands.first()) }
    Panel("Local rules") {
        Note("One command per event on real connections. Saving replaces the rule for that event.")
        Options(Backup.events,event,{ it }) { event = it }
        Options(Backup.commands,command,{ it.replace('_',' ') }) { command = it }
        Button({ app.scope.launch { dao.rule(Rule(event,command)) } }) { Text("Save rule") }
        rules.forEach { rule ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("${rule.event} → ${rule.command}",Modifier.weight(1f))
                TextButton({ app.scope.launch { dao.deleteRule(rule.event) } }) { Text("Remove") }
            }
        }
    }
    Panel("Auto Game mode") {
        var name by rememberSaveable { mutableStateOf(app.prefs.getString("gamePackage",null).orEmpty()) }
        Note("For one foreground app. Optional Usage access lets OpenMelody check the active app locally and restore Game mode when you leave.")
        OutlinedTextField(name,{ name = it.trim().take(180) },label = { Text("Game package name") },singleLine = true)
        TextButton({ runCatching { context.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)) } }) { Text("Open Usage access") }
        Button({
            app.prefs.edit { putString("gamePackage",name) }
            app.wellness.watchGames()
            app.tell(if (name.isBlank()) "Game rule off" else "Saved · Requires Usage access")
        }) { Text(if (name.isBlank()) "Disable app rule" else "Save game") }
    }
    Panel("Tasker & MacroDroid") {
        var token by remember { mutableStateOf(app.prefs.getString("automation",null)) }
        Setting("Allow local broadcasts",token != null) {
            token = if (it) UUID.randomUUID().toString() else null
            app.prefs.edit { putString("automation",token) }
        }
        if (token != null) {
            Note("Send an explicit broadcast with two string extras. Keep the token private. Toggle off to revoke it.")
            SelectionContainer {
                Text("dev.openmelody.CONTROL\nPackage dev.openmelody\nClass dev.openmelody.AutomationReceiver\ncommand=CYCLE\ntoken=$token",fontFamily = FontFamily.Monospace)
            }
            Note((Backup.commands + listOf("CYCLE","DSP","GAME","LOCK","DUAL")).joinToString(", "))
        }
    }
}

@Composable
private fun Library(app: MelodyApp) {
    val dao = app.store.dao
    val presets by remember { dao.presets() }.collectAsState(emptyList())
    val settings = app.dsp.state.collectAsState().value.settings
    var name by rememberSaveable { mutableStateOf("") }
    var incoming by remember { mutableStateOf<Backup.Snapshot?>(null) }
    val export = rememberLauncherForActivityResult(CreateDocument("application/json")) { uri ->
        if (uri != null) app.scope.launch {
            val ok = runCatching {
                val content = app.store.export(app.dsp.state.value.settings.toJson())
                withContext(Dispatchers.IO) {
                    checkNotNull(app.contentResolver.openOutputStream(uri,"wt")).bufferedWriter().use { it.write(content) }
                }
            }.isSuccess
            app.tell(if (ok) "Backup saved" else "Could not save backup")
        }
    }
    val import = rememberLauncherForActivityResult(OpenDocument()) { uri ->
        if (uri != null) app.scope.launch {
            incoming = runCatching {
                withContext(Dispatchers.IO) {
                    val text = checkNotNull(app.contentResolver.openInputStream(uri)).bufferedReader().use { reader ->
                        val buffer = CharArray(2_000_001)
                        var n = 0
                        while (n < buffer.size) {
                            val count = reader.read(buffer,n,buffer.size-n)
                            if (count < 1) break
                            n += count
                        }
                        String(buffer,0,n)
                    }
                    Backup.decode(text).also {
                        DspSettings.fromJson(it.audio)
                        it.presets.forEach { p -> DspSettings.fromJson(p.json) }
                    }
                }
            }.getOrNull()
            if (incoming == null) app.tell("Invalid or oversized backup. Nothing changed.")
        }
    }
    Panel("DSP presets") {
        OutlinedTextField(name,{ name = it.take(48) },singleLine = true,label = { Text("Preset name") })
        Button({ app.scope.launch {
            dao.preset(Preset(name.trim(),settings.toJson()))
            name = ""
        } },enabled = name.isNotBlank() && (presets.size < 100 || presets.any { it.name == name.trim() })) { Text("Save current sound") }
        presets.forEach { p ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(p.name,Modifier.weight(1f))
                TextButton({ app.dsp.restore(p.json); app.tell("Loaded ${p.name}") }) { Text("Load") }
                TextButton({ app.scope.launch { dao.deletePreset(p.name) } }) { Text("Delete") }
            }
        }
    }
    Panel("JSON backup") {
        Note("Includes DSP settings, presets and rules. Device identifiers, controls, access tokens, logs, history and locations stay out of backups.")
        Row {
            Button({ export.launch("OpenMelody.json") }) { Text("Back up") }
            TextButton({ import.launch(arrayOf("application/json","text/plain","application/octet-stream")) }) { Text("Restore…") }
        }
    }
    incoming?.let { snapshot ->
        AlertDialog(onDismissRequest = { incoming = null },title = { Text("Replace local settings?") },
            text = { Text("This replaces your DSP settings, presets and rules with ${snapshot.presets.size} presets and these rules.\n" +
                snapshot.rules.joinToString("\n") { "${it.event} → ${it.command}" }) },
            confirmButton = { TextButton({
                incoming = null
                app.scope.launch {
                    runCatching {
                        dao.replace(snapshot.presets,snapshot.rules)
                        app.dsp.restore(snapshot.audio)
                        app.store.saveAudio(snapshot.audio)
                    }.onSuccess { app.tell("Restored") }.onFailure { app.tell("Storage error during restore") }
                }
            }) { Text("Replace") } },dismissButton = { TextButton({ incoming = null }) { Text("Cancel") } })
    }
}

@Composable
private fun Preferences(app: MelodyApp,dynamic: Boolean,setDynamic: (Boolean) -> Unit) {
    var popup by remember { mutableStateOf(app.prefs.getBoolean("popup",false)) }
    val permission = rememberLauncherForActivityResult(RequestPermission()) {
        popup = it
        app.prefs.edit { putBoolean("popup",it) }
    }
    Panel("Appearance & alerts") {
        if (Build.VERSION.SDK_INT >= 31) Setting("Dynamic color",dynamic,change = setDynamic)
        Setting("Connection pop-up",popup) {
            if (it && Build.VERSION.SDK_INT >= 33 && !app.has(Manifest.permission.POST_NOTIFICATIONS))
                permission.launch(Manifest.permission.POST_NOTIFICATIONS)
            else { popup = it; app.prefs.edit { putBoolean("popup",it) } }
        }
        Note("Android controls pop-ups and alerts. Battery alerts use the lower earbud at 20% and 10%.")
    }
    Panel("Credits") {
        Text("A-Audio Elite (bass mode)")
        Note("AutoEq by Jaakko Pasanen · InnerFidelity measurements · via OPRA · CC BY-SA 4.0. Original ten filters supplied in the brief. Curves, adjustments and derived approximations are shared under the same license.")
        SelectionContainer { Note("github.com/jaakkopasanen/AutoEq\ngithub.com/opra-project/OPRA\ncreativecommons.org/licenses/by-sa/4.0/") }
        Note("Robert Bristow-Johnson · Audio EQ Cookbook. Protocol research and community references are listed in PROTOCOL_NOTES.md.")
        Note("OpenMelody 0.1 · Independent companion for OnePlus Nord Buds 3 Pro · 064414")
    }
}
