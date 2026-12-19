package org.opendroid.dive

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.content.Context
import android.graphics.Rect
import android.os.Build
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import org.opendroid.dive.core.*

internal class Snapshot(val screen: ScreenState, val live: List<AccessibilityNodeInfo>) : AutoCloseable {
    @Suppress("DEPRECATION")
    override fun close() {
        if (Build.VERSION.SDK_INT < 33) live.forEach { it.recycle() }
    }
}
// Service contexts may carry a different window token. Create one window context per session.
internal fun Context.overlayContext(): Context {
    val display = getSystemService(android.hardware.display.DisplayManager::class.java)
        .getDisplay(android.view.Display.DEFAULT_DISPLAY)
    return createWindowContext(checkNotNull(display), WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
}
internal fun Context.displaySize(): Rect =
    getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds

internal class ScreenReader(private val service: AccessibilityService, private val gate: PackageGate,
                            private val visual: Context) {
    fun locked() = service.getSystemService(KeyguardManager::class.java).isKeyguardLocked
    @Suppress("DEPRECATION")
    fun read(): Snapshot? {
        if (locked()) return null
        val windows = service.windows
        val front = try {
            val active = windows.singleOrNull { it.type == AccessibilityWindowInfo.TYPE_APPLICATION &&
                it.isActive && it.isFocused && !it.isInPictureInPictureMode && it.displayId == android.view.Display.DEFAULT_DISPLAY }
            if (windows.count { it.type == AccessibilityWindowInfo.TYPE_APPLICATION } != 1) null
            else active?.id
        } finally {
            if (Build.VERSION.SDK_INT < 33) windows.forEach { it.recycle() }
        } ?: return null
        val root = service.rootInActiveWindow ?: return null
        val live = mutableListOf<AccessibilityNodeInfo>()
        val nodes = mutableListOf<UiNode>()
        val size = visual.displaySize()
        var blocked = false
        var opaque = false
        var visited = 0
        var returned = false
        fun release(n: AccessibilityNodeInfo) { if (Build.VERSION.SDK_INT < 33) n.recycle() }
        fun scan(n: AccessibilityNodeInfo, parent: Int?, depth: Int) {
            if (++visited > 300 || depth > 24 || nodes.size == 120) {
                blocked = true
                release(n)
                return
            }
            if (!n.isVisibleToUser) { release(n); return }
            val id = nodes.size
            live.add(n)
            val role = n.className?.toString().orEmpty().substringAfterLast('.').take(40)
                .takeIf { it.matches(Regex("[A-Za-z][A-Za-z0-9_]{0,39}")) } ?: "View"
            val rect = Rect().also(n::getBoundsInScreen)
            val raw = if (n.isEditable) n.hintText else n.text?.takeIf { it.isNotBlank() } ?: n.contentDescription
            val name = raw?.toString().orEmpty().replace(Regex("\\s+"), " ").trim()
            val password = n.isPassword || Privacy.secret(n.contentDescription?.toString().orEmpty()) || (Build.VERSION.SDK_INT >= 34 && n.isAccessibilityDataSensitive) ||
                Privacy.secret(name) || Privacy.secret(n.viewIdResourceName?.substringAfter('/')?.replace('_',' ').orEmpty())
            if (password || n.packageName?.toString()?.let { !gate.allows(it) } == true) blocked = true
            if (listOf("WebView","Canvas","SurfaceView","TextureView").any { role.contains(it, true) })
                opaque = true
            val label = if (password || Privacy.mask(name)) "[hidden]" else name.take(80)
            nodes.add(UiNode(id, parent, role, label, Box(rect.left, rect.top, rect.right, rect.bottom),
                n.isEnabled, n.isClickable, n.isLongClickable, n.isEditable, n.isScrollable, password,
                if (n.isCheckable) n.isChecked else null))
            for (i in 0 until n.childCount) {
                if (blocked) break
                n.getChild(i)?.let { scan(it, id, depth + 1) }
            }
        }
        try {
            val pkg = root.packageName?.toString().orEmpty()
            if (!gate.allows(pkg) || root.windowId != front) {
                release(root)
                return null
            }
            scan(root, null, 0)
            val result = Snapshot(ScreenState(pkg, front, size.width(), size.height(),
                nodes, opaqueContent = opaque, restricted = blocked), live)
            returned = true
            return result
        } finally {
            if (!returned) live.forEach(::release)
        }
    }
}
