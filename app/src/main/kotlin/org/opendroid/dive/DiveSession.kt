package org.opendroid.dive

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.widget.Toast
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.opendroid.dive.core.*
import java.util.Locale
import java.util.UUID

internal class DiveSession(
    private val service: DiveAccessibilityService, val config: SessionConfig,
    captureRequested: Boolean, private val finished: () -> Unit
) : Commands {
    val id: String = UUID.randomUUID().toString()
    val alive = MutableStateFlow(true)
    var wantsCapture = captureRequested
        private set
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val visual = service.overlayContext()
    private val reader = ScreenReader(service, config.gate, visual)
    private val policy = SafetyPolicy(config.gate)
    private val title = config.mode.name + "  /  " + config.route.title
    private val overlay = OverlayController(visual, this, Panel(title, "Open " + config.gate.target + " and tap Next"))
    private var capture: ScreenCaptureManager? = null
    private var release: (() -> Unit)? = null
    private var current: Job? = null
    private var choice: CompletableDeferred<Boolean>? = null
    private var serial = 0L
    private val history = mutableListOf<String>()
    private var remaining = 8
    private var goal = config.goal
    private val router = config.router(::metric)
    private var tts: OfflineSpeaker? = null
    private var lastRequest = -2000L
    private var editing = false
    private var lastScreen: ScreenState? = null
    private var totalUsd = 0.0
    private var unknown = false
    private var lastMetric = ""

    fun start() {
        overlay.show()
        if (config.speak) tts = OfflineSpeaker(service)
        scope.launch {
            try {
                repeat(600) {
                    delay(500)
                    if (reader.locked() || !Settings.canDrawOverlays(service)) {
                        stop("Locked or overlay permission removed")
                        return@launch
                    }
                }
                stop("Five-minute session ended")
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { fail(e) }
        }
    }

    fun attach(manager: ScreenCaptureManager, close: () -> Unit) {
        if (!alive.value || !wantsCapture) { close(); return }
        capture = manager
        release = close
    }

    private fun releaseCapture() {
        wantsCapture = false
        capture = null
        release?.invoke()
        release = null
    }
    private fun metric(m: Metric) {
        val usd = m.usd
        if (usd == null) unknown = true else totalUsd += usd
        val cost = if (unknown) "cost unknown" else String.format(Locale.US, "USD %.5f", totalUsd)
        lastMetric = m.model.take(20) + " · " + m.millis + " ms · " + m.outcome + " · " + cost
    }
    private fun panel(text: String, paused: Boolean = false, busy: Boolean = false) =
        Panel(title, text, metric = lastMetric, paused = paused, busy = busy)
    private fun invalidate() {
        serial++
        choice?.cancel()
        choice = null
        current?.cancel()
        current = null
        tts?.quiet()
        lastScreen = null
    }
    override fun kill() = stop("Stopped")
    override fun takeover() = stop("You have control")
    override fun pause() {
        if (editing) return
        if (overlay.state.paused) {
            overlay.state = panel("Ready. Tap Next for a fresh step.")
        } else {
            invalidate()
            releaseCapture()
            overlay.state = panel("Paused · capture off", paused = true)
        }
    }
    fun stop(reason: String) {
        if (!alive.value) return
        alive.value = false
        invalidate()
        scope.cancel()
        releaseCapture()
        cleanup("speaker") { tts?.close() }
        overlay.close()
        finished()
        Toast.makeText(service, reason.take(100), Toast.LENGTH_SHORT).show()
    }
    fun windowChanged(pkg: String) {
        if (!editing && !config.gate.allows(pkg) &&
            (current?.isActive == true || overlay.state.box != null || overlay.state.path.isNotEmpty())) {
            invalidate()
            overlay.state = panel("App changed. Return to " + config.gate.target)
        }
    }
    override fun edit() {
        if (editing || !alive.value) return
        invalidate()
        releaseCapture()
        editing = true
        overlay.state = panel("Listening for a new instruction", paused = true)
        try {
            service.startActivity(Intent(service, CommandActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra("id", id))
        } catch (e: Exception) { fail(e) }
    }
    fun speech(event: Speech) {
        if (!editing || !alive.value) return
        when (event) {
            Speech.Started -> {
                invalidate()
                overlay.state = panel("Listening…", paused = true)
            }
            is Speech.Partial -> overlay.state = panel(event.text.take(120), paused = true)
            is Speech.Final -> overlay.state = panel("Check the transcript before continuing", paused = true)
        }
    }
    fun edited(instruction: String?) {
        if (!alive.value || !editing) return
        editing = false
        if (instruction != null && instruction.isNotBlank() && instruction.length <= 240 && !Privacy.mask(instruction)) {
            goal = instruction
            history.clear()
            lastScreen = null
            overlay.state = panel("Updated · return to the target and tap Next")
        } else overlay.state = panel("Edit cancelled", paused = true)
    }
    override fun choose(nonce: Long, yes: Boolean) {
        if (nonce == serial && alive.value && !editing) choice?.complete(yes)
    }
    private suspend fun confirm(text: String, box: Box? = null, image: Bitmap? = null): Boolean {
        val answer = CompletableDeferred<Boolean>()
        choice = answer
        val key = ++serial
        overlay.state = panel(config.gate.target, busy = true)
            .copy(review = text, box = box, preview = image, nonce = key)
        return try {
            withTimeoutOrNull(15000L) { answer.await() } ?: throw ReviewTimedOut()
        } finally {
            if (serial == key) {
                choice = null
                overlay.state = panel("Checking the screen…", busy = true)
            }
        }
    }
    private class ReviewTimedOut : Exception()

    override fun next() {
        if (!alive.value || editing || current?.isActive == true || overlay.state.paused) return
        current = scope.launch {
            try { step() }
            catch (e: ReviewTimedOut) { overlay.state = panel("Review expired. No action taken.") }
            catch (e: TimeoutCancellationException) { stop("Screen request timed out") }
            catch (e: CancellationException) { throw e }
            catch (e: Refusal) { stop("Provider declined this step") }
            catch (e: Exception) { fail(e) }
        }
    }
    private fun fail(e: Exception) {
        Log.e("Dive", "Session failed (" + e.javaClass.simpleName + ")")
        stop("Session ended · " + e.javaClass.simpleName)
    }
    private fun snapshot(): ScreenState? = reader.read()?.use { it.screen }
    private suspend fun withFrame(s: ScreenState): ScreenState {
        val manager = capture ?: return s
        if (!s.needsPixels || config.route == Route.LOCAL) return s
        val image = manager.preview(s, overlay.bounds()) ?: return s
        val bitmap = checkNotNull(BitmapFactory.decodeByteArray(image.jpeg, 0, image.jpeg.size))
        val share = confirm("Review for private details. Send to " + config.route.title +
            " for this step, including configured fallback?", image = bitmap)
        return if (share) s.copy(frame = image) else s
    }
    private suspend fun step() {
        if (remaining <= 0) { stop("Eight-step limit reached"); return }
        val s = snapshot()
        if (s == null) {
            overlay.state = panel("Open only " + config.gate.target + " in full screen")
            return
        }
        if (!policy.inspect(s)) { stop("Sensitive or unsupported screen. Take over."); return }
        val now = SystemClock.elapsedRealtime()
        if (now - lastRequest < 2000L) {
            overlay.state = panel("Wait two seconds between requests")
            return
        }
        if (!s.needsPixels && lastScreen == s && config.mode == Mode.COACH) {
            overlay.state = overlay.state.copy(caption = "Screen unchanged. Follow the guide or edit the goal.")
            return
        }
        overlay.state = panel("Reading controls…", busy = true)
        val state = withFrame(s)
        if (snapshot()?.sameTree(s) != true) {
            overlay.state = panel("Screen changed. Tap Next to refresh.")
            return
        }
        remaining--
        lastRequest = SystemClock.elapsedRealtime()
        lastScreen = s
        val turn = Turn(goal, config.mode, state, history.toList())
        overlay.state = panel("Thinking · " + remaining + " steps left", busy = true)
        val action = router.next(turn, plan = history.isEmpty() && config.planner.isNotBlank())
        currentCoroutineContext().ensureActive()
        if (snapshot()?.sameTree(s) != true) {
            overlay.state = panel("Screen changed. Proposal discarded.")
            return
        }
        when (val d = policy.decide(turn, action)) {
            is Decision.HandOff -> stop(d.reason)
            is Decision.Finish -> stop("Result · " + d.message)
            is Decision.Guide -> {
                overlay.state = panel("Guide · " + d.caption).copy(box = d.box, path = d.path)
                tts?.say(d.caption)
                if (action !is AgentAction.AskConfirmation) history.add("Guidance displayed")
            }
            is Decision.Review -> {
                val permission = Approval(turn, action, SystemClock.elapsedRealtime())
                if (!confirm(d.summary, d.box)) {
                    overlay.state = panel("Declined. Edit the instruction or take over.")
                    return
                }
                val accepted = service.execute(reader, policy, action, permission, overlay.bounds())
                if (!accepted) { stop("Target changed or Android declined the step"); return }
                history.add(when (action) {
                    is AgentAction.Type -> "Replaced text in node " + action.node
                    else -> d.summary
                })
                if (action == AgentAction.Home || action == AgentAction.Back || config.route == Route.LOCAL)
                    stop("One step dispatched. You have control.")
                else overlay.state = panel("Step dispatched. Check the result, then tap Next.")
            }
        }
    }
}
