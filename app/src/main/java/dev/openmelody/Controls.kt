package dev.openmelody

import android.content.Intent
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.openmelody.gestures.*
import dev.openmelody.protocol.Action
import dev.openmelody.protocol.Key
import dev.openmelody.protocol.Side
import dev.openmelody.protocol.Slot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val Slot.label get() = when (this) {
    Slot.SINGLE -> "Single tap"
    Slot.DOUBLE -> "Double tap"
    Slot.TRIPLE -> "Triple tap"
    Slot.HOLD -> "Touch & hold (1s)"
    Slot.LONG_HOLD -> "Long touch & hold"
}

private val Side.label get() = if (this == Side.RIGHT) "Right" else "Left"

private val Action.label get() = when (this) {
    Action.NONE -> "None"
    Action.PLAY_PAUSE -> "Play / Pause"
    Action.PREVIOUS -> "Previous"
    Action.NEXT -> "Next"
    Action.ANC_CYCLE -> "ANC cycle"
    Action.VOLUME_UP -> "Volume up"
    Action.VOLUME_DOWN -> "Volume down"
    Action.GAME_MODE -> "Game mode"
    Action.VOICE_ASSISTANT -> "Voice assistant"
}

@Composable
fun Controls(controller: GestureController, modifier: Modifier = Modifier) {
    val control by controller.state.collectAsState()
    val buds by controller.buds.collectAsState()
    val connected = buds.connected && !control.busy
    val editable = connected && !control.temporaryProfile
    var side by rememberSaveable { mutableStateOf(Side.RIGHT) }
    var selected by remember(controller) { mutableStateOf<Key?>(null) }
    var voicePicker by remember(controller) { mutableStateOf(false) }
    val accent = MaterialTheme.colorScheme.primary
    val context = LocalContext.current
    Column(
        modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text("Touch controls", fontWeight = FontWeight.Bold, fontSize = 30.sp, lineHeight = 36.sp)
        Caption(when {
            !buds.connected -> "Connect your buds or start Mock to edit controls."
            controller.simulated -> "Mock · earbud writes are simulated. Android action preferences apply to real connections."
            else -> "Close HeyMelody while editing. It may display a different label for custom holds."
        })
        Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.primaryContainer) {
            Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Right hold  →  Play / Pause", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Text("Left hold cycles ANC. Long hold lowers volume on the left and raises it on the right.",
                    style = MaterialTheme.typography.bodyMedium)
                Button(controller::quickPreset, Modifier.fillMaxWidth(), enabled = editable) {
                    Text("Apply quick preset")
                }
            }
        }
        if (control.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (control.message.isNotEmpty()) {
            Text(control.message, color = accent, style = MaterialTheme.typography.bodyMedium)
        }
        ControlSwitch("Unlock All Actions (Experimental)", "Offer every action on all five slots.",
            control.unlocked, !control.busy, controller::setUnlocked)
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp))
            .background(MaterialTheme.colorScheme.surfaceContainer).padding(4.dp)) {
            Side.entries.forEach { ear ->
                val active = side == ear
                Box(
                    Modifier.weight(1f).clip(RoundedCornerShape(24.dp))
                        .background(if (active) accent else MaterialTheme.colorScheme.surfaceContainer)
                        .selectable(active, role = Role.Tab) { side = ear }
                        .heightIn(min = 48.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text("${ear.label} bud", fontWeight = FontWeight.SemiBold,
                        color = if (active) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface)
                }
            }
        }
        ControlGroup {
            Slot.entries.forEachIndexed { index, slot ->
                val key = Key(side, slot)
                val attempt = control.attempts[key]
                if (index > 0) HorizontalDivider(Modifier.padding(start = 54.dp), color = MaterialTheme.colorScheme.outlineVariant)
                Row(
                    Modifier.fillMaxWidth().clickable(enabled = !control.busy) { selected = key }
                        .padding(horizontal = 14.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    TapSymbol(slot)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(slot.label, fontWeight = FontWeight.Medium)
                        Text(buds.mappings[key]?.label ?: "Not reported", style = MaterialTheme.typography.bodyMedium, color = accent)
                        if (slot == Slot.SINGLE) Caption("Unbound by default")
                        control.rawActions[key]?.let { Caption("Phone · ${it.title}") }
                        if (attempt != null) {
                            val status = when (attempt.verdict) {
                                Verdict.VERIFIED -> if (controller.simulated) "VERIFIED IN MOCK" else "VERIFIED ON BUDS"
                                Verdict.REJECTED -> "REJECTED / NEEDS FALLBACK"
                                Verdict.UNSUPPORTED -> "SLOT UNAVAILABLE"
                                Verdict.UNCONFIRMED -> "READ-BACK UNCONFIRMED"
                            }
                            Text("${attempt.requested.label} · $status",
                                color = if (attempt.verdict == Verdict.VERIFIED) accent else MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.labelSmall)
                        }
                    }
                    Text("›", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 24.sp)
                }
            }
        }
        OutlinedButton(controller::inspectSlots, Modifier.fillMaxWidth(), enabled = connected) {
            Text("Read controls again")
        }
        Text("Temporary profiles", style = MaterialTheme.typography.titleLarge)
        ControlGroup {
            ControlSwitch(
                "Touch Lock", "Silence phone actions and request None on every reported slot. Rejected slots may still respond.",
                control.locked, connected
            ) { controller.toggleLock() }
            ControlSwitch(
                "Auto single-bud profile",
                "With one bud in the case, tap once for play / pause, twice for next or three times for previous.",
                control.autoSolo, connected && !control.locked, controller::setAutoSolo
            )
            if (control.pendingRestore || control.locked || control.autoSolo) {
                TextButton(controller::restoreProfile, Modifier.fillMaxWidth(), enabled = connected) {
                    Text("End profiles and restore controls")
                }
            }
        }
        Caption("Profiles can change controls on the earbuds. End them before disconnecting. If interrupted, reconnect to restore.")
        Text("Android actions", style = MaterialTheme.typography.titleLarge)
        Caption("For a rejected hold, choose a phone action in its slot. The buds must send a raw event for it to run.")
        ControlGroup {
            ControlSwitch(
                "Voice Assistant Hijack Mode",
                "Use a voice shortcut as a fallback when your phone routes voice commands here. This affects all such commands while connected.",
                control.voiceEnabled, !control.busy, controller::setVoice
            )
            TextButton({ voicePicker = true }, Modifier.fillMaxWidth()) {
                Text("Voice shortcut · ${control.voiceAction.title}")
            }
        }
        if (control.voiceEnabled) Caption("Map a slot to Voice assistant or use a stock assistant gesture. Select OpenMelody if Android shows a chooser. Some phones reserve the shortcut.")
        val actions = control.rawActions.values + control.voiceAction
        if (PhoneAction.SEEK_BACK in actions || PhoneAction.SEEK_FORWARD in actions) {
            Caption("To seek by 10 seconds, Android requires notification access to find the active player. OpenMelody does not store notifications.")
            TextButton({
                runCatching { context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
                    .onFailure { Toast.makeText(context, "Open Notification access in Settings.", Toast.LENGTH_LONG).show() }
            }) { Text("Set up media seek access") }
        }
        if (PhoneAction.LAUNCH in actions) LaunchPicker(control.appPackage, controller::setLaunchPackage)
        if (PhoneAction.TASKER in actions) Caption("In Tasker, listen for dev.openmelody.GESTURE. The source extra identifies the slot or voice shortcut.")
        if (PhoneAction.SPEAK in actions) Caption("Uses an installed offline English text-to-speech voice.")
        OutlinedButton({ controller.restoreControls(factory = true) }, Modifier.fillMaxWidth(), enabled = editable) {
            Text("Restore Factory Controls")
        }
        Caption("Applies the default media controls to both buds. Double tap skips forward, triple tap goes back and hold cycles ANC. Single tap and long hold are off.")
        TextButton({ controller.restoreControls(factory = false) }, Modifier.fillMaxWidth(), enabled = editable) {
            Text("Restore first recorded controls")
        }
        Spacer(Modifier.height(24.dp))
    }

    selected?.let { key ->
        val mapping = buds.mappings[key]
        var phone by remember(key) { mutableStateOf(false) }
        if (phone) {
            ActionPicker(control.rawActions[key], true, { selected = null }) {
                controller.setPhoneAction(key, it)
                selected = null
            }
        } else {
            AlertDialog(
                onDismissRequest = { selected = null },
                title = { Text("${key.side.label} · ${key.slot.label}") },
                text = {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        Caption(when {
                            mapping == null -> "No confirmed row. Read controls before applying an action."
                            !editable -> "End any temporary profile before editing."
                            !control.unlocked -> "Enable Unlock All Actions for additional choices."
                            else -> "Each change is read back. Firmware may reject this action."
                        })
                        GesturePolicy.choices(key.slot, control.unlocked).forEach { action ->
                            Choice(action.label, mapping == action, editable && mapping != null) {
                                controller.assign(key, action)
                                selected = null
                            }
                        }
                    }
                },
                dismissButton = { TextButton({ phone = true }) { Text("Phone action") } },
                confirmButton = { TextButton({ selected = null }) { Text("Close") } }
            )
        }
    }
    if (voicePicker) ActionPicker(control.voiceAction, false, { voicePicker = false }) {
        controller.setPhoneAction(null, it)
        voicePicker = false
    }
}

@Composable
private fun ControlGroup(content: @Composable ColumnScope.() -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = RoundedCornerShape(22.dp)) {
        Column(Modifier.fillMaxWidth(), content = content)
    }
}

@Composable
private fun Caption(text: String) {
    Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun ControlSwitch(
    title: String, description: String, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit
) {
    Row(
        Modifier.fillMaxWidth().toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = onChange).padding(14.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.Medium)
            Caption(description)
        }
        Switch(checked, null, enabled = enabled)
    }
}

@Composable
private fun TapSymbol(slot: Slot) {
    val accent = MaterialTheme.colorScheme.primary
    Canvas(Modifier.size(28.dp)) {
        val count = when (slot) {
            Slot.SINGLE -> 1
            Slot.DOUBLE -> 2
            Slot.TRIPLE -> 3
            else -> 0
        }
        if (count > 0) repeat(count) { i ->
            drawCircle(accent, 3.dp.toPx(), center + Offset((i - (count - 1) * 0.5f) * 9.dp.toPx(), 0f))
        } else {
            val half = Offset(if (slot == Slot.HOLD) 5.dp.toPx() else 10.dp.toPx(), 0f)
            drawLine(accent, center - half, center + half, 6.dp.toPx(), StrokeCap.Round)
        }
    }
}

@Composable
private fun Choice(title: String, selected: Boolean, enabled: Boolean = true, click: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = click).heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        RadioButton(selected, null, enabled = enabled)
        Text(title)
    }
}

@Composable
private fun ActionPicker(
    selected: PhoneAction?, raw: Boolean, dismiss: () -> Unit, choose: (PhoneAction?) -> Unit
) {
    AlertDialog(onDismissRequest = dismiss, title = { Text(if (raw) "Raw event" else "Voice shortcut") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (raw) {
                    Caption("Only applies when the device sends a gesture event. Built-in earbud actions may still run.")
                    Choice("Off", selected == null) { choose(null) }
                }
                PhoneAction.entries.forEach { action ->
                    Choice(action.title, action == selected) { choose(action) }
                }
            }
        },
        confirmButton = { TextButton(dismiss) { Text("Cancel") } }
    )
}

@Composable
@Suppress("DEPRECATION")
private fun LaunchPicker(selected: String, choose: (String) -> Unit) {
    var show by remember { mutableStateOf(false) }
    val context = LocalContext.current
    TextButton({ show = true }) { Text("Launch · ${selected.ifBlank { "Choose app" }}") }
    if (!show) return
    val apps by produceState(emptyList<Pair<String, String>>(), context) {
        value = withContext(Dispatchers.IO) {
            val pm = context.packageManager
            pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
                .filter { it.activityInfo.packageName != context.packageName }
                .map { it.activityInfo.packageName to it.loadLabel(pm).toString() }
                .distinctBy { it.first }.sortedBy { it.second.lowercase() }
        }
    }
    AlertDialog(onDismissRequest = { show = false }, title = { Text("Launch app") },
        text = {
            LazyColumn(Modifier.heightIn(max = 400.dp)) {
                items(apps) { (packageName, label) ->
                    Choice(label, packageName == selected) {
                        choose(packageName)
                        show = false
                    }
                }
            }
        },
        confirmButton = { TextButton({ show = false }) { Text("Close") } }
    )
}
