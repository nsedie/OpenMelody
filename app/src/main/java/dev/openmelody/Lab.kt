package dev.openmelody

import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.openmelody.gestures.GestureController
import dev.openmelody.protocol.*
import dev.openmelody.transport.BleConfig
import dev.openmelody.transport.BudsState
import dev.openmelody.transport.MockNordBuds3ProTransport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

@Composable
fun Lab(app: MelodyApp, session: Session, s: BudsState, connect: () -> Unit) {
    val codec by app.codec.collectAsState()
    val controls by session.controls.state.collectAsState()
    val link = when {
        s.connecting -> "Connecting"
        !s.connected -> "Disconnected"
        session.demo -> "Simulated"
        else -> "Connected"
    }
    Page("Developer Lab") {
        Panel("Nord Buds 3 Pro  ·  064414") {
            Text("$link  ·  ${s.mode.shortName()}", color = MaterialTheme.colorScheme.primary)
            if (s.message.isNotBlank() && !session.demo) Note(s.message)
            Note("Firmware  ·  ${s.firmware ?: "Not reported"}\nSerial  ·  Redacted\nCodec  ·  ${codec ?: "Unknown"}")
            Button(connect, Modifier.fillMaxWidth(), enabled = !controls.busy) {
                Text("Choose connection")
            }
            Note("Auto, RFCOMM Classic, BLE GATT OPOv1 or Mock. Firmware information is read-only.")
        }
        if (session.buds is MockNordBuds3ProTransport && s.connected) {
            SimulatorPanel(session.buds, s)
        }
        ProbePanel(session.controls, s)
        PacketConsole(app, session, s)
        HandshakePanel(app)
    }
}

@Composable
private fun ProbePanel(controller: GestureController, s: BudsState) {
    val state by controller.state.collectAsState()
    var slot by remember(controller) { mutableStateOf(Slot.HOLD) }
    val key = Key(Side.RIGHT, slot)
    val present = key in s.mappings
    val ready = s.connected && !state.busy
    Panel("Safe gesture slot prober") {
        Note("Read the controls first. Only recognized, unambiguous rows are writable. Unfamiliar codes are never tried.")
        OutlinedButton(controller::inspectSlots, Modifier.fillMaxWidth(), enabled = ready) {
            Text("Read slots on both buds")
        }
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Side.entries.forEach { side ->
                listOf(Slot.HOLD, Slot.LONG_HOLD).forEach { hold ->
                    val action = s.mappings[Key(side, hold)]
                    val hint = if (hold == Slot.HOLD) "1s" else "long"
                    Text(
                        "${if (side == Side.LEFT) "L" else "R"} $hint · act ${hold.act.hexByte()} · " +
                            if (action == null) "no row" else "fn ${action.fn.hexByte()} ${action.name}",
                        fontFamily = FontFamily.Monospace, fontSize = 12.sp
                    )
                }
            }
            if (s.unknownSlots.isNotEmpty()) {
                Note("Other rows · read-only")
                Text(s.unknownSlots.joinToString("\n"), fontFamily = FontFamily.Monospace, fontSize = 12.sp)
            }
        }
        Options(listOf(Slot.HOLD, Slot.LONG_HOLD), slot,
            { if (it == Slot.HOLD) "Right hold (1s)" else "Right long hold" }) { slot = it }
        Note(when {
            state.temporaryProfile -> "End temporary profiles on the Touch tab before testing."
            !s.connected -> "Connect a device before testing."
            !present -> "No matching row reported. Read the controls again."
            controller.simulated -> "This test changes one simulated slot."
            else -> "This changes one real slot and immediately reads it back. Close HeyMelody and check the physical gesture afterward."
        })
        Button(
            {
                if (slot == Slot.HOLD) controller.probeRightHold() else controller.probeLongHold()
            },
            Modifier.fillMaxWidth(), enabled = ready && present && !state.temporaryProfile
        ) { Text("Write Play / Pause and verify") }
        if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (state.message.isNotBlank()) Text(state.message, color = MaterialTheme.colorScheme.primary)
        Note("Use Touch to restore the first recorded settings or try an Android action after a rejection.")
    }
}

private fun Int.hexByte() = toString(16).uppercase().padStart(2, '0')

@Composable
private fun SimulatorPanel(mock: MockNordBuds3ProTransport, s: BudsState) {
    var reject by remember(mock) { mutableStateOf(mock.rejectHold) }
    var expanded by remember { mutableStateOf(false) }
    Panel("Mock simulator") {
        Setting("Reject hold writes", reject) { reject = it; mock.rejectHold = it }
        Note("Try the same hold probe with this switch on and off.")
        OutlinedButton({ expanded = !expanded }) { Text(if (expanded) "Hide sensors" else "Simulate sensor events") }
        if (expanded) {
            val left = s.left.battery ?: 0
            val right = s.right.battery ?: 0
            val case = s.case.battery ?: 0
            Steps("Left %", left, 0..100) { mock.simulateBattery(it, right, case) }
            Steps("Right %", right, 0..100) { mock.simulateBattery(left, it, case) }
            Steps("Case %", case.coerceAtLeast(1), 1..100) { mock.simulateBattery(left, right, it) }
            TextButton({ mock.simulateBattery(left, right, 0) }) { Text("Close lid · send 0% case") }
            Note("Case ${pct(s.case.battery)} · last seen ${s.caseSeen?.let(::time) ?: "unknown"}")
            val positions = listOf(Wear.IN_EAR, Wear.OUT, Wear.IN_CASE)
            val label = { value: Wear -> value.name.lowercase().replace('_', ' ').replaceFirstChar { it.uppercase() } }
            Text("Left bud", fontWeight = FontWeight.Medium)
            Options(positions, s.left.wear, label) { mock.simulateWear(it, s.right.wear) }
            Text("Right bud", fontWeight = FontWeight.Medium)
            Options(positions, s.right.wear, label) { mock.simulateWear(s.left.wear, it) }
            Text("Unsolicited ANC event", fontWeight = FontWeight.Medium)
            Options(Anc.entries.toList(), s.anc, { it.label() }, mock::simulateAnc)
            Button({ mock.simulateGesture(Key(Side.RIGHT, Slot.HOLD)) }) { Text("Send right hold event") }
            Note("Set a phone action under Touch to see its simulated result in the prober. Mock never controls your player.")
        }
    }
}

@Composable
private fun HandshakePanel(app: MelodyApp) {
    var draft by remember { mutableStateOf(app.bleConfig) }
    var token by remember { mutableStateOf(draft.token) }
    var hello by remember { mutableStateOf(draft.helloMs.toString()) }
    var pace by remember { mutableStateOf(draft.paceMs.toString()) }
    var reveal by remember { mutableStateOf(false) }
    val valid = token.length == 8 && (hello.toLongOrNull() ?: 0L) in 50L..10000L &&
        (pace.toLongOrNull() ?: 0L) in 50L..10000L
    Panel("BLE handshake") {
        Text("HELLO  ${OpoV1.hello().hex()}", fontFamily = FontFamily.Monospace, fontSize = 12.sp)
        Note("REGISTER uses a four-byte community token. Its device and session scope is unknown. Changes stay in memory until the app process ends.")
        OutlinedTextField(
            token, { value ->
                val compact = value.filterNot { it.isWhitespace() }
                if (compact.matches(Regex("[a-fA-F0-9]{0,8}"))) token = compact.uppercase()
            }, Modifier.fillMaxWidth(), label = { Text("REGISTER · 8 hex digits") },
            visualTransformation = if (reveal) VisualTransformation.None else PasswordVisualTransformation(),
            trailingIcon = { TextButton({ reveal = !reveal }) { Text(if (reveal) "Hide" else "Show") } },
            singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password)
        )
        fun accepted(input: String) = input.length <= 5 && input.all { it in '0'..'9' }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(hello, { if (accepted(it)) hello = it }, Modifier.weight(1f),
                label = { Text("HELLO · ms") }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
            OutlinedTextField(pace, { if (accepted(it)) pace = it }, Modifier.weight(1f),
                label = { Text("Pace · ms") }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
        }
        Note("Waits are 50–10,000 ms. Short waits may drop the link. Pace applies after REGISTER and between BLE writes.")
        Setting("Alternate BLE ANC mapping", draft.observedMapping) { draft = draft.copy(observedMapping = it) }
        Note("Choose the alternate mapping only if the reported mode differs from what you hear.")
        Button({
            draft = BleConfig(token, hello.toLong(), pace.toLong(), draft.observedMapping)
            app.bleConfig = draft
            app.tell("Handshake updated for the next BLE connection")
        }, enabled = valid, modifier = Modifier.fillMaxWidth()) { Text("Apply on next connection") }
        TextButton({
            draft = BleConfig()
            token = draft.token
            hello = draft.helloMs.toString()
            pace = draft.paceMs.toString()
            app.bleConfig = draft
            app.tell("Restored default handshake for the next connection")
        }) { Text("Restore handshake defaults") }
    }
}

@Composable
private fun PacketConsole(app: MelodyApp, session: Session, s: BudsState) {
    val lines by session.buds.log.collectAsState()
    var filter by remember { mutableStateOf("All") }
    var snapshot by remember(session) { mutableStateOf<List<String>?>(null) }
    val visible = (snapshot ?: lines).filter { filter == "All" || it.startsWith(filter) }.asReversed()
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri != null) {
            val report = diagnosticReport(s, snapshot ?: lines)
            app.scope.launch(Dispatchers.IO) {
                val saved = runCatching {
                    checkNotNull(app.contentResolver.openOutputStream(uri, "wt")).bufferedWriter().use { it.write(report) }
                }.isSuccess
                app.tell(if (saved) "Redacted diagnostics exported" else "Could not save diagnostics")
            }
        }
    }
    Panel("Packet console · ${s.mode.shortName()}") {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Box(Modifier.weight(1f)) {
                Options(listOf("All", "TX", "RX"), filter, { it }) { filter = it }
            }
            TextButton({ snapshot = if (snapshot == null) lines else null }) {
                Text(if (snapshot == null) "Pause" else "Resume")
            }
        }
        LazyColumn(
            Modifier.fillMaxWidth().height(235.dp).background(MaterialTheme.colorScheme.background,
                RoundedCornerShape(14.dp)).padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (visible.isEmpty()) item { Note("Waiting for packets…") }
            items(visible) { line ->
                val ink = when {
                    line.startsWith("TX") -> MaterialTheme.colorScheme.primary
                    line.startsWith("RX") -> MaterialTheme.colorScheme.secondary
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                }
                Text(line, color = ink, fontSize = 12.sp, lineHeight = 17.sp, fontFamily = FontFamily.Monospace)
            }
        }
        Note("Newest first. Export includes connection status, mapped slots and packet headers. Tokens, payloads, names, serial numbers and addresses are omitted.")
        OutlinedButton({ export.launch("OpenMelody-diagnostics.txt") }, Modifier.fillMaxWidth()) {
            Text("Export redacted diagnostics")
        }
    }
}

// Build an allowlisted report. Do not copy free-form messages, raw rows or exception strings.
internal fun diagnosticReport(s: BudsState, lines: List<String>): String = buildString {
    appendLine("OpenMelody · 064414 · Android API ${Build.VERSION.SDK_INT}")
    appendLine("Mode ${s.mode} · Connected ${s.connected} · ANC ${s.anc}")
    appendLine("Known slots ${s.mappings.size} · Other rows ${s.unknownSlots.size}")
    s.mappings.forEach { (key, action) ->
        appendLine("${key.side} ${key.slot} ${key.slot.act.hexByte()} => ${action.fn.hexByte()} ${action.name}")
    }
    appendLine("Recent packet headers")
    val header = Regex("""^(TX|RX)\s+(AA(?: [0-9A-F]{2}){6})(?: |$)""")
    lines.takeLast(160).forEach { line ->
        header.find(line)?.let { appendLine("${it.groupValues[1]} ${it.groupValues[2]}") }
    }
}
