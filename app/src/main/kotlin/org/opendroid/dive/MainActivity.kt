package org.opendroid.dive

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import androidx.core.net.toUri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import org.opendroid.dive.core.*
import org.opendroid.dive.providers.Edge

internal val Mint = Color(0xFF77F2C6)
internal val Mist = Color(0xFFB7CBD7)
internal val Night = Color(0xFF09141F)
@Composable
internal fun DiveTheme(body: @Composable () -> Unit) {
    MaterialTheme(colorScheme = darkColorScheme(primary = Mint, onPrimary = Night,
        background = Night, surface = Color(0xFF102334), onSurface = Color(0xFFF5FAFF),
        onSurfaceVariant = Mist, outline = Color(0xFF516574)), content = body)
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        window.decorView.filterTouchesWhenObscured = true
        setContent { DiveTheme { Setup() } }
    }

    @Composable
    private fun Setup() {
        var consent by remember { mutableStateOf(false) }
        var showDisclosure by remember { mutableStateOf(false) }
        val connected by DiveAccessibilityService.connected.collectAsState()
        var overlay by remember { mutableStateOf(Settings.canDrawOverlays(this)) }
        var mode by remember { mutableStateOf(Mode.COACH) }
        var route by remember { mutableStateOf(Route.LOCAL) }
        var pkg by remember { mutableStateOf("org.opendroid.practice") }
        var goal by remember { mutableStateOf("Tap Blue") }
        var url by remember { mutableStateOf("http://127.0.0.1:8787") }
        var token by remember { mutableStateOf("") }
        var model by remember { mutableStateOf("") }
        var planner by remember { mutableStateOf("") }
        var price by remember { mutableStateOf("") }
        var planPrice by remember { mutableStateOf("") }
        var structured by remember { mutableStateOf(true) }
        var remote by remember { mutableStateOf(false) }
        var pixels by remember { mutableStateOf(false) }
        var audio by remember { mutableStateOf(false) }
        var speak by remember { mutableStateOf(false) }
        var error by remember { mutableStateOf("") }
        var pending by remember { mutableStateOf<SessionConfig?>(null) }
        var running by remember { mutableStateOf(false) }
        LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
            overlay = Settings.canDrawOverlays(this)
            running = DiveAccessibilityService.active?.session != null
        }
        fun start(c: SessionConfig, data: Intent?) {
            try {
                val service = checkNotNull(DiveAccessibilityService.active)
                check(Settings.canDrawOverlays(this))
                service.begin(c, data)
                running = true
                val launch = packageManager.getLaunchIntentForPackage(c.gate.target)
                if (launch != null) startActivity(launch)
                else moveTaskToBack(true)
            } catch (e: Exception) {
                DiveAccessibilityService.active?.session?.stop("Launch failed")
                error = "Check access and target package · " + e.javaClass.simpleName
            }
        }
        val projection = rememberLauncherForActivityResult(StartActivityForResult()) { result ->
            val c = pending
            pending = null
            if (c != null && result.resultCode == Activity.RESULT_OK && result.data != null)
                start(c, result.data)
            else error = "Capture declined. Turn off screen review to use the tree alone."
        }
        fun requestScreen() {
            val pm = getSystemService(MediaProjectionManager::class.java)
            val intent = if (Build.VERSION.SDK_INT >= 34) pm.createScreenCaptureIntent(
                MediaProjectionConfig.createConfigForDefaultDisplay()) else pm.createScreenCaptureIntent()
            projection.launch(intent)
        }
        val notifications = rememberLauncherForActivityResult(RequestPermission()) { granted ->
            if (granted) requestScreen()
            else {
                pending = null
                error = "Screen review uses the notification Stop button. Turn off review or enable notifications."
            }
        }
        fun openSettings(intent: Intent) {
            try { startActivity(intent) }
            catch (e: Exception) { error = "Settings unavailable · " + e.javaClass.simpleName }
        }
        fun prices(s: String): Prices? {
            if (s.isBlank()) return null
            val values = s.split(",").map { it.trim().toDouble() }
            require(values.size == 2)
            return Prices(values[0], values[1])
        }
        val online = route != Route.LOCAL
        Column(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(
            Color(0xFF103746), Night, Night))).safeDrawingPadding().imePadding()
            .verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text("OPENDROID    /    01", color = Mint, fontSize = 12.sp, letterSpacing = 2.sp,
                fontWeight = FontWeight.Bold)
            Text("Dive", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 48.sp)
            Text("One app. One reviewed step at a time.", color = Mist)
            if (running) OutlinedButton(onClick = {
                DiveAccessibilityService.active?.session?.stop("Session closed")
                running = false
            }) { Text("End current session") }
            Group("01    Access") {
                if (!consent) Button(onClick = { showDisclosure = true }) { Text("Review accessibility use") }
                else {
                    Text("Accessibility consent given for this visit.", color = Mist, fontSize = 13.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedButton(onClick = { openSettings(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }) {
                            Text(if (connected) "Service ✓" else "Enable service")
                        }
                        OutlinedButton(onClick = { openSettings(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            ("package:" + packageName).toUri())) }) {
                            Text(if (overlay) "Overlay ✓" else "Allow overlay")
                        }
                    }
                }
            }
            Group("02    Your task") {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Mode.entries.forEach { m ->
                        FilterChip(selected = m == mode, onClick = { mode = m },
                            label = { Text(if (m == Mode.COACH) "Coach" else "Execute") })
                    }
                }
                Text(if (mode == Mode.COACH) "Follow a highlight or caption yourself."
                    else "Review every action. Sensitive steps return control to you.", color = Mist)
                Field("Allowed package", pkg) { pkg = it }
                Field("Instruction", goal) { goal = it.take(240) }
                Text("Try “Tap Blue” in Dive Practice. Offline also understands long press, scroll, type, back and home.",
                    color = Mist, fontSize = 13.sp)
                Toggle("Read guides aloud with an offline voice", speak) { speak = it }
            }
            Group("03    Model") {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    Route.entries.forEach { r ->
                        FilterChip(selected = r == route, onClick = {
                            if (r != route) {
                                route = r
                                remote = false
                                pixels = false
                                audio = false
                                model = ""
                                planner = ""
                                price = ""
                                planPrice = ""
                            }
                        }, label = { Text(r.title) })
                    }
                }
                if (online) {
                    Field("Edge origin", url) { url = it; remote = false }
                    Field("Session token · never an API key", token, true) { token = it }
                    Field("Routine model ID", model) { model = it }
                    Field("Optional planner ID", planner) { planner = it }
                    Field("Routine USD / 1M · input,output", price) { price = it }
                    if (planner.isNotBlank()) Field("Planner USD / 1M · input,output", planPrice) { planPrice = it }
                    if (route == Route.OSS) Toggle("Server supports JSON schema", structured) { structured = it }
                    Toggle("Share the goal, package, filtered labels and reviewed frames with this edge and its provider. Fees may apply.",
                        remote) { remote = it }
                    Toggle("Allow screen review for missing controls or custom views. Images can contain private information.",
                        pixels) { pixels = it }
                    if (route == Route.CLOUD) Toggle("Send microphone turns to OpenAI via this edge when I press Record.",
                        audio) { audio = it }
                } else Text("Uses visible labels on this phone. No server, token or screen sharing.", color = Mist)
            }
            if (error.isNotBlank()) Text(error, color = Color(0xFFFFA798))
            if (!consent || !connected || !overlay) Text("Complete Access above to start.", color = Mist)
            Button(modifier = Modifier.fillMaxWidth().height(56.dp),
                enabled = consent && connected && overlay && (!online || remote) && pending == null,
                onClick = {
                    error = ""
                    try {
                        val config = SessionConfig(PackageGate(pkg.trim()), mode, goal.trim(), route,
                            if (online) Edge(url.trim(), token.trim()) else null, model.trim(), planner.trim(),
                            structured, audio, speak, prices(price), prices(planPrice))
                        if (online && pixels) {
                            pending = config
                            if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(
                                Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
                                notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
                            else requestScreen()
                        } else start(config, null)
                    } catch (e: Exception) {
                        pending = null
                        error = "Check the package, non-sensitive goal and any edge settings · " + e.javaClass.simpleName
                    }
                }) { Text(if (mode == Mode.COACH) "Start Coach" else "Start Execute") }
            Text("Sideload build · Stop ends the session. Disable system access separately in Android Settings.",
                fontSize = 12.sp, color = Mist)
        }
        if (showDisclosure) AlertDialog(onDismissRequest = { showDisclosure = false },
            title = { Text("Accessibility access") },
            text = { Text("During a session Dive reads visible text, control positions and app identity in your selected app. Coach uses them for guidance. Execute can click, scroll, replace text and navigate after each approval. Remote modes share filtered controls and your goal with your chosen server. Controls can reveal private data. Android grants broader access until you disable the service in Settings. Use only on your own device.") },
            confirmButton = { TextButton(onClick = { consent = true; showDisclosure = false }) { Text("I agree") } },
            dismissButton = { TextButton(onClick = { showDisclosure = false }) { Text("Decline") } })
    }
}

@Composable
internal fun Group(title: String, body: @Composable ColumnScope.() -> Unit) {
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(22.dp)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
            Text(title, fontWeight = FontWeight.SemiBold, color = Mint, fontSize = 16.sp)
            body()
        }
    }
}
@Composable
internal fun Field(label: String, value: String, secure: Boolean = false, change: (String) -> Unit) {
    OutlinedTextField(value, change, label = { Text(label) }, singleLine = true,
        visualTransformation = if (secure) PasswordVisualTransformation() else VisualTransformation.None,
        shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth())
}
@Composable
private fun Toggle(label: String, value: Boolean, change: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked = value, onCheckedChange = change)
        Text(label, fontSize = 13.sp, lineHeight = 18.sp)
    }
}
