package org.opendroid.dive

import android.content.Context
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.graphics.Rect
import android.hardware.input.InputManager
import android.provider.Settings
import android.view.Gravity
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.*
import androidx.savedstate.*
import org.opendroid.dive.core.Box
import org.opendroid.dive.core.Point

internal data class Panel(
    val label: String, val caption: String, val metric: String = "",
    val box: Box? = null, val path: List<Point> = emptyList(),
    val busy: Boolean = false, val paused: Boolean = false,
    val review: String? = null, val preview: Bitmap? = null,
    val nonce: Long = 0
)

internal interface Commands {
    fun next()
    fun pause()
    fun takeover()
    fun kill()
    fun edit()
    fun choose(nonce: Long, yes: Boolean)
}

private class WindowOwner : LifecycleOwner, SavedStateRegistryOwner, ViewModelStoreOwner {
    private val registry = LifecycleRegistry(this)
    private val saved = SavedStateRegistryController.create(this)
    override val lifecycle: Lifecycle get() = registry
    override val savedStateRegistry get() = saved.savedStateRegistry
    override val viewModelStore = ViewModelStore()
    init {
        saved.performAttach()
        saved.performRestore(null)
        registry.currentState = Lifecycle.State.RESUMED
    }
    fun destroy() {
        registry.currentState = Lifecycle.State.DESTROYED
        viewModelStore.clear()
    }
}

internal class OverlayController(
    private val context: Context, private val commands: Commands, initial: Panel
) : AutoCloseable {
    private val wm = context.getSystemService(WindowManager::class.java)
    private val owner = WindowOwner()
    private val common = LayoutParams.FLAG_NOT_FOCUSABLE or
        LayoutParams.FLAG_NOT_TOUCH_MODAL
    private val ink = view()
    private val controls = view()
    private val dock = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
        LayoutParams.TYPE_APPLICATION_OVERLAY, common or LayoutParams.FLAG_SECURE, PixelFormat.TRANSLUCENT).apply {
        gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
        y = (12 * context.resources.displayMetrics.density).toInt()
    }
    private var closed = false
    var state by mutableStateOf(initial)

    private fun view() = ComposeView(context).apply {
        setViewTreeLifecycleOwner(owner)
        setViewTreeViewModelStoreOwner(owner)
        setViewTreeSavedStateRegistryOwner(owner)
    }

    fun show() {
        check(Settings.canDrawOverlays(context))
        ink.setContent {
            val panel = state
            Canvas(Modifier.fillMaxSize()) {
                val position = IntArray(2)
                ink.getLocationOnScreen(position)
                fun point(x: Int, y: Int) = Offset((x - position[0]).toFloat(), (y - position[1]).toFloat())
                val line = 4.dp.toPx()
                panel.box?.let { b ->
                    drawRoundRect(Mint, point(b.left, b.top), Size(b.width.toFloat(), b.height.toFloat()),
                        androidx.compose.ui.geometry.CornerRadius(line * 2), style = Stroke(line))
                }
                panel.path.zipWithNext().forEach { (a,b) ->
                    drawLine(Mint, point(a.x, a.y), point(b.x,b.y), line)
                }
            }
        }
        controls.filterTouchesWhenObscured = true
        controls.setContent { DiveTheme { Controls(state, commands, ::move) } }
        val canvas = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT,
            LayoutParams.TYPE_APPLICATION_OVERLAY, common or LayoutParams.FLAG_NOT_TOUCHABLE or
                LayoutParams.FLAG_LAYOUT_IN_SCREEN, PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.START
            alpha = minOf(.72f, context.getSystemService(InputManager::class.java)
                .maximumObscuringOpacityForTouch)
        }
        try {
            wm.addView(ink, canvas)
            wm.addView(controls, dock)
        } catch (e: Exception) {
            close()
            throw e
        }
    }

    fun bounds(): Rect {
        val xy = IntArray(2)
        controls.getLocationOnScreen(xy)
        return Rect(xy[0], xy[1], xy[0] + controls.width, xy[1] + controls.height)
    }
    private fun move() {
        dock.gravity = if (dock.gravity and Gravity.VERTICAL_GRAVITY_MASK == Gravity.TOP)
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL else Gravity.TOP or Gravity.CENTER_HORIZONTAL
        try { wm.updateViewLayout(controls, dock) }
        catch (e: RuntimeException) {
            android.util.Log.e("Dive", "Overlay update failed (" + e.javaClass.simpleName + ")")
            commands.kill()
        }
    }
    override fun close() {
        if (closed) return
        closed = true
        listOf(controls, ink).forEach { v ->
            cleanup("overlay") { if (v.parent != null) wm.removeViewImmediate(v) }
            cleanup("composition") { v.disposeComposition() }
        }
        cleanup("window lifecycle") { owner.destroy() }
    }
}

@Composable
private fun Controls(p: Panel, commands: Commands, move: () -> Unit) {
    Surface(shape = RoundedCornerShape(24.dp), color = Color(0xFF102334),
        modifier = Modifier.padding(horizontal = 6.dp).widthIn(max = 354.dp)) {
        Column(Modifier.padding(horizontal = 13.dp, vertical = 6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(p.label, color = Mint, fontWeight = FontWeight.Bold, fontSize = 12.sp,
                    modifier = Modifier.weight(1f), maxLines = 1)
                Mini("Move", move)
                Mini(if (p.paused) "Resume" else "Pause", commands::pause)
                Mini("Stop", commands::kill, Color(0xFFFF9186))
            }
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                Details(p, commands)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically) {
                Mini("Take over", commands::takeover)
                Mini("Edit / Mic", commands::edit)
                if (!p.busy && !p.paused && p.review == null) {
                    Button(onClick = commands::next) { Text("Next") }
                } else if (p.busy && p.review == null) {
                    CircularProgressIndicator(Modifier.padding(12.dp).size(18.dp), strokeWidth = 2.dp)
                }
            }
        }
    }
}

@Composable
private fun Details(p: Panel, commands: Commands) {
    Text(p.caption, fontSize = 14.sp, lineHeight = 18.sp)
    if (p.metric.isNotBlank()) Text(p.metric, color = Mist, fontSize = 11.sp, maxLines = 1)
    if (p.review != null) {
        p.preview?.let {
            Image(it.asImageBitmap(), "Exact image to share",
                Modifier.fillMaxWidth().heightIn(max = 222.dp))
        }
        Text(p.review, fontSize = 14.sp, color = Color(0xFFFFDA99), lineHeight = 18.sp)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            Mini(if (p.preview == null) "Reject" else "Tree only", { commands.choose(p.nonce, false) })
            Button(onClick = { commands.choose(p.nonce, true) }) {
                Text(if (p.preview == null) "Approve once" else "Share image")
            }
        }
    }
}

@Composable
private fun Mini(label: String, click: () -> Unit, color: Color = Mint) {
    TextButton(onClick = click, contentPadding = PaddingValues(horizontal = 7.dp)) {
        Text(label, color = color, fontSize = 13.sp)
    }
}
