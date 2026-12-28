package dev.openmelody

import androidx.core.content.edit

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.*
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import dev.openmelody.transport.*

// Bluetooth starts this with NEW_TASK. Never bring the main UI in front of video.
class VoiceShortcutActivity : android.app.Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (intent.action == Intent.ACTION_VOICE_COMMAND && intent.component?.className == "$packageName.VoiceCommand") {
            melody.session.value.controls.handleVoiceCommand()
        }
        finish()
    }
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { Root(melody) { pickerOpen = it } }
    }
    override fun onStart() {
        super.onStart()
        melody.foreground = true
        if (!isFinishing && !pickerOpen) melody.enter()
    }
    private var pickerOpen = false
    override fun onStop() { melody.foreground = false; super.onStop() }
}

private val night = darkColorScheme(
    primary = Color(0xFFB5BAFF), onPrimary = Color(0xFF191C48),
    primaryContainer = Color(0xFF292B51), onPrimaryContainer = Color(0xFFE2E2FF),
    secondary = Color(0xFFA0E9D0), secondaryContainer = Color(0xFF292B51),
    onSecondaryContainer = Color(0xFFD7D9FF), background = Color.Black, surface = Color(0xFF101014),
    surfaceContainer = Color(0xFF18181E), surfaceContainerLow = Color(0xFF141419),
    surfaceContainerHigh = Color(0xFF202028), surfaceVariant = Color(0xFF25252F),
    onSurfaceVariant = Color(0xFFBBBAC8), outlineVariant = Color(0xFF383841)
)
private enum class Tab(val title: String, val icon: ImageVector) {
    HOME("Buds", Icons.Rounded.Headphones), SOUND("Sound", Icons.Rounded.GraphicEq),
    TOUCH("Touch", Icons.Rounded.TouchApp), TOOLS("Tools", Icons.Rounded.Tune),
    LAB("Lab", Icons.Rounded.Science)
}

@Composable
private fun Root(app: MelodyApp, pickerChanged: (Boolean) -> Unit) {
    val session by app.session.collectAsState()
    val buds by session.buds.state.collectAsState()
    var tab by rememberSaveable { mutableStateOf(Tab.HOME) }
    var picker by rememberSaveable { mutableStateOf(!app.nearby() && session.buds is WaitingForDevice) }
    SideEffect { pickerChanged(picker) }
    val host = remember { SnackbarHostState() }
    var dynamic by remember { mutableStateOf(app.prefs.getBoolean("dynamic",false)) }
    val colors = if (Build.VERSION.SDK_INT >= 31 && dynamic)
        dynamicDarkColorScheme(LocalContext.current).copy(background = Color.Black) else night
    LaunchedEffect(app) { app.messages.collect { host.showSnackbar(it) } }
    BackHandler(tab != Tab.HOME) { tab = Tab.HOME }
    MaterialTheme(colorScheme = colors) {
        Scaffold(
            snackbarHost = { SnackbarHost(host) },
            topBar = {
                Row(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 18.dp,vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Icon(painterResource(R.drawable.ic_mark),null,Modifier.size(29.dp),tint = colors.primary)
                    Spacer(Modifier.width(5.dp))
                    Text("OpenMelody",fontSize = 18.sp,fontWeight = FontWeight.SemiBold,modifier = Modifier.weight(1f))
                    Surface(onClick = { picker = true },color = colors.surfaceContainer,shape = RoundedCornerShape(50)) {
                        Row(Modifier.padding(horizontal = 13.dp,vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Icon(Icons.Rounded.Circle,null,Modifier.size(8.dp),
                                tint = if (session.demo) Color(0xFFFFCF92) else if (buds.connected) colors.secondary else colors.outline)
                            Text(when {
                                !buds.connected && !buds.connecting -> app.preferredMode.shortName()
                                session.demo -> "Mock"
                                buds.connecting -> "Linking"
                                else -> buds.mode.shortName()
                            },style = MaterialTheme.typography.labelLarge)
                            Icon(Icons.Rounded.ExpandMore,"Choose connection",Modifier.size(16.dp))
                        }
                    }
                }
            },
            bottomBar = {
                NavigationBar(containerColor = Color(0xFF0D0D11),tonalElevation = 0.dp) {
                    Tab.entries.forEach { item ->
                        NavigationBarItem(selected = tab == item,onClick = { tab = item },
                            icon = { Icon(item.icon,null) }, label = { Text(item.title,maxLines = 1) })
                    }
                }
            }
        ) { padding ->
            Box(Modifier.fillMaxSize().padding(padding),contentAlignment = Alignment.TopCenter) {
                Box(Modifier.widthIn(max = 640.dp).fillMaxSize()) {
                    when (tab) {
                        Tab.HOME -> Deck(app,session,buds,{picker = true},{tab = Tab.TOUCH},{tab = Tab.SOUND})
                        Tab.TOUCH -> Controls(session.controls)
                        Tab.SOUND -> SoundScreen(app.dsp) { gains -> Hardware(app,buds,gains) }
                        Tab.TOOLS -> Tools(app,session,buds,dynamic) { dynamic = it; app.prefs.edit { putBoolean("dynamic",it) } }
                        Tab.LAB -> Lab(app,session,buds) { picker = true }
                    }
                }
            }
        }
        if (picker) ConnectDialog(app,buds) { picker = false }
    }
}

fun Mode.shortName() = when (this) {
    Mode.AUTO -> "Auto"
    Mode.CLASSIC -> "RFCOMM"
    Mode.BLE -> "BLE"
    Mode.MOCK -> "Mock"
}

@SuppressLint("MissingPermission")
@Composable
private fun ConnectDialog(app: MelodyApp,s: BudsState,close: () -> Unit) {
    val context = LocalContext.current
    var mode by rememberSaveable { mutableStateOf(app.preferredMode) }
    var paired by remember { mutableStateOf(app.paired()) }
    var granted by remember { mutableStateOf(app.nearby()) }
    fun refresh() {
        granted = app.nearby()
        paired = app.paired()
        if (granted && mode != Mode.MOCK && !s.connected && !s.connecting && app.connectPreferred(mode,paired)) close()
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { refresh() }
    val bluetooth = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { refresh() }
    AlertDialog(onDismissRequest = close, title = { Text("Connection") },text = {
        Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Pair in Bluetooth settings first. Close HeyMelody while using custom controls or audio.")
            Options(Mode.entries.toList(),mode,{ it.shortName() }) { mode = it }
            Note(when (mode) {
                Mode.AUTO -> "Try RFCOMM Classic first, then BLE GATT if the socket is busy."
                Mode.BLE -> "OPOv1 · BLE features depend on firmware. Use Classic for touch controls."
                Mode.CLASSIC -> "Classic · Best for gesture read-back."
                Mode.MOCK -> "Simulate 064414 locally without connecting to Bluetooth."
            })
            if (mode == Mode.MOCK) Button({ app.switchTo(mode); close() }) { Text("Start simulator") }
            else {
                if (!granted) Button({ permission.launch(buildList {
                    if (Build.VERSION.SDK_INT >= 31) add(Manifest.permission.BLUETOOTH_CONNECT)
                    if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
                }.toTypedArray()) }) { Text("Allow nearby devices") }
                else if (paired.isEmpty()) Note("No paired Nord Buds 3 Pro found. Keep the original Bluetooth name and refresh.")
                paired.forEach { device ->
                    Button({ app.switchTo(mode,device); close() },Modifier.fillMaxWidth()) {
                        Text("Connect · ${device.name} · ${device.address.takeLast(5)}")
                    }
                }
                TextButton({ bluetooth.launch(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) }) { Text("Bluetooth settings") }
                if (granted) TextButton({ refresh() }) { Text("Refresh list") }
            }
        }
    },confirmButton = { TextButton(close) { Text("Close") } },dismissButton = {
        if (s.connected || s.connecting || app.monitoringDevice) TextButton({ app.disconnect(); close() }) { Text("Disconnect") }
    })
}

@Composable
fun Page(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text(title,fontSize = 30.sp,lineHeight = 36.sp,fontWeight = FontWeight.Bold)
        content()
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
fun Panel(title: String, content: @Composable ColumnScope.() -> Unit) {
    Surface(shape = RoundedCornerShape(24.dp),color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.fillMaxWidth().padding(18.dp),verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(title,fontWeight = FontWeight.SemiBold,fontSize = 18.sp)
            content()
        }
    }
}

@Composable
fun Note(text: String) = Text(text,color = MaterialTheme.colorScheme.onSurfaceVariant,style = MaterialTheme.typography.bodyMedium)

@Composable
fun Setting(text: String, value: Boolean?, enabled: Boolean = true, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(),verticalAlignment = Alignment.CenterVertically,horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(text,Modifier.weight(1f))
        if (value != null) Switch(value,change,enabled = enabled) else Note("Unavailable")
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun <T> Options(values: List<T>, selected: T?, label: (T) -> String, choose: (T) -> Unit) {
    val palette = MaterialTheme.colorScheme
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp),verticalArrangement = Arrangement.spacedBy(2.dp)) {
        values.forEach { value ->
            val active = selected == value
            Surface(onClick = { choose(value) },shape = RoundedCornerShape(11.dp),
                modifier = Modifier.semantics { this.selected = active },
                color = if (active) palette.primaryContainer else palette.surfaceContainerHigh,
                contentColor = if (active) palette.onPrimaryContainer else palette.onSurfaceVariant,
                border = if (active) BorderStroke(1.dp,palette.primary.copy(alpha=.65f)) else null
            ) {
                Text(label(value),Modifier.padding(horizontal = 10.dp,vertical = 9.dp),
                    fontWeight = FontWeight.Medium, fontSize = 13.sp, lineHeight = 17.sp)
            }
        }
    }
}

@Composable
fun Steps(label: String,value: Int,range: IntRange,enabled: Boolean = true,change: (Int) -> Unit) {
    var n by remember(value) { mutableIntStateOf(value) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label,Modifier.widthIn(min = 52.dp),style = MaterialTheme.typography.labelLarge)
        Slider(n.toFloat(), { n = kotlin.math.round(it).toInt() },Modifier.weight(1f),enabled = enabled,
            valueRange = range.first.toFloat()..range.last.toFloat(),steps = (range.last-range.first-1).takeIf { it in 1..20 } ?: 0,
            onValueChangeFinished = { change(n) })
        Text(n.toString(),Modifier.width(30.dp),color = MaterialTheme.colorScheme.primary)
    }
}
