package org.opendroid.dive

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.*
import org.opendroid.dive.core.*
import org.opendroid.dive.providers.OpenAiRealtimeAudio

class CommandActivity : ComponentActivity() {
    private var audio: Job? = null
    private var draft by mutableStateOf("")
    private var status by mutableStateOf("")
    private var listening by mutableStateOf(false)
    private var session: DiveSession? = null
    private var committed = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val target = DiveAccessibilityService.active?.session
        if (target == null || intent.getStringExtra("id") != target.id) { finish(); return }
        session = target
        enableEdgeToEdge()
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        window.decorView.filterTouchesWhenObscured = true
        setContent {
            DiveTheme {
                val alive by target.alive.collectAsState()
                LaunchedEffect(alive) { if (!alive) finish() }
                val mic = rememberLauncherForActivityResult(RequestPermission()) {
                    if (it) record(target) else status = "Mic unavailable. Type instead."
                }
                Column(Modifier.fillMaxSize().background(Night).safeDrawingPadding().imePadding()
                    .verticalScroll(rememberScrollState()).padding(24.dp)
                    .padding(top = 150.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    Text("Redirect Dive", style = MaterialTheme.typography.headlineLarge, color = Mint)
                    Text("Previous step cancelled. Check the new instruction before continuing.", color = Mist)
                    Field("New instruction", draft) { draft = it.take(240) }
                    Text(if (target.config.voiceCloud) "OpenAI microphone · up to 10 seconds"
                        else "On-device speech · requires a local language pack", color = Mist)
                    OutlinedButton(onClick = {
                        if (listening) audio?.cancel()
                        else if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
                            PackageManager.PERMISSION_GRANTED) record(target)
                        else mic.launch(Manifest.permission.RECORD_AUDIO)
                    }) { Text(if (listening) "Cancel recording" else "Record") }
                    Text(status, color = Mist)
                    Button(enabled = !listening && draft.isNotBlank() && !Privacy.mask(draft), onClick = {
                        committed = true
                        target.edited(draft.trim())
                        finish()
                    }) { Text("Use instruction") }
                    TextButton(onClick = { finish() }) { Text("Cancel") }
                }
            }
        }
    }
    private fun record(dive: DiveSession) {
        if (listening || !dive.alive.value) return
        listening = true
        status = "Listening…"
        audio = lifecycleScope.launch {
            try {
                val source: VoicePipeline = if (dive.config.voiceCloud)
                    OpenAiRealtimeAudio(checkNotNull(dive.config.edge), microphone(this@CommandActivity))
                    else DeviceSpeech(this@CommandActivity)
                withTimeout(22000L) {
                    source.events().collect { e ->
                        dive.speech(e)
                        when (e) {
                            Speech.Started -> status = "Speak now"
                            is Speech.Partial -> draft = e.text.take(240)
                            is Speech.Final -> {
                                status = if (e.text.length <= 240) "Review transcript" else "Too long. Try again."
                                draft = e.text.takeIf { it.length <= 240 }.orEmpty()
                            }
                        }
                    }
                }
            } catch (e: TimeoutCancellationException) { status = "Recording timed out" }
            catch (e: CancellationException) { status = "Recording cancelled"; throw e }
            catch (e: Exception) { status = "Voice unavailable · " + e.javaClass.simpleName + ". Type instead." }
            finally { listening = false }
        }
    }
    override fun onStop() {
        audio?.cancel()
        super.onStop()
    }
    override fun onDestroy() {
        audio?.cancel()
        if (!committed && !isChangingConfigurations) session?.edited(null)
        super.onDestroy()
    }
}
