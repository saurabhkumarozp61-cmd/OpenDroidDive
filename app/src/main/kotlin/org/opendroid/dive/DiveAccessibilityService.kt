package org.opendroid.dive

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Path
import android.graphics.Rect
import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo as Node
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.opendroid.dive.core.*
import kotlin.coroutines.resume

class DiveAccessibilityService : AccessibilityService() {
    companion object {
        internal var active: DiveAccessibilityService? = null
            private set
        internal val connected = MutableStateFlow(false)
    }
    internal var session: DiveSession? = null
        private set

    override fun onServiceConnected() {
        super.onServiceConnected()
        active = this
        connected.value = true
    }
    internal fun begin(config: SessionConfig, consent: Intent?) {
        session?.stop("Session replaced")
        val next = DiveSession(this, config, consent != null) { session = null }
        session = next
        try {
            next.start()
            if (consent != null) startForegroundService(Intent(this, CaptureService::class.java)
                .putExtra("consent", consent).putExtra("id", next.id))
        } catch (e: Exception) {
            next.stop("Session startup failed")
            throw e
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            val pkg = event.packageName?.toString() ?: return
            if (pkg != packageName) session?.windowChanged(pkg)
        }
    }
    override fun onInterrupt() { session?.stop("Accessibility interrupted") }
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        session?.stop("Display changed. Start a fresh session.")
    }
    private fun detach() {
        session?.stop("Accessibility disconnected")
        if (active === this) {
            active = null
            connected.value = false
        }
    }
    override fun onUnbind(intent: Intent?): Boolean { detach(); return super.onUnbind(intent) }
    override fun onDestroy() { detach(); super.onDestroy() }

    /** Main-thread re-read and dispatch. Proposals never supply raw gesture coordinates. */
    internal suspend fun execute(
        reader: ScreenReader, policy: SafetyPolicy, action: AgentAction,
        approval: Approval, controls: Rect
    ): Boolean {
        currentCoroutineContext().ensureActive()
        val fresh = reader.read() ?: return false
        fresh.use {
            if (!approval.consume(SystemClock.elapsedRealtime(), it.screen, policy)) return false
            val n = (action as? AgentAction.Target)?.let { a -> fresh.live.getOrNull(a.node) }
            currentCoroutineContext().ensureActive()
            return when (action) {
                is AgentAction.Tap -> n!!.performAction(Node.ACTION_CLICK)
                is AgentAction.LongPress -> n!!.performAction(Node.ACTION_LONG_CLICK)
                is AgentAction.Type -> n!!.performAction(Node.ACTION_SET_TEXT, Bundle().apply {
                    putCharSequence(Node.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, action.text)
                })
                is AgentAction.Scroll -> {
                    val operation = if (action.down) Node.ACTION_SCROLL_FORWARD else Node.ACTION_SCROLL_BACKWARD
                    if (n!!.actionList.any { a -> a.id == operation }) n.performAction(operation)
                    else swipe(fresh.screen.nodes[action.node].box, action.down, controls)
                }
                AgentAction.Back -> performGlobalAction(GLOBAL_ACTION_BACK)
                AgentAction.Home -> performGlobalAction(GLOBAL_ACTION_HOME)
                else -> false
            }
        }
    }
    private suspend fun swipe(box: Box, down: Boolean, controls: Rect): Boolean {
        val x = box.left + box.width / 2
        val upper = box.top + box.height / 4
        val lower = box.bottom - box.height / 4
        if (lower - upper < 90 || Rect.intersects(controls, Rect(x - 18, upper, x + 18, lower)))
            return false
        val path = Path().apply {
            moveTo(x.toFloat(), (if (down) lower else upper).toFloat())
            lineTo(x.toFloat(), (if (down) upper else lower).toFloat())
        }
        val gesture = GestureDescription.Builder().addStroke(
            GestureDescription.StrokeDescription(path, 0, 300)).build()
        return withTimeoutOrNull(1300L) {
            suspendCancellableCoroutine<Boolean> { c ->
                val callback = object : GestureResultCallback() {
                    override fun onCompleted(g: GestureDescription) { if (c.isActive) c.resume(true) }
                    override fun onCancelled(g: GestureDescription) { if (c.isActive) c.resume(false) }
                }
                if (!dispatchGesture(gesture, callback, null) && c.isActive) c.resume(false)
            }
        } ?: false
    }
}
