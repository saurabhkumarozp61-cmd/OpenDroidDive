package org.opendroid.dive

import android.content.Context
import android.graphics.*
import androidx.core.graphics.get
import androidx.core.graphics.createBitmap
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.*
import org.opendroid.dive.core.CompressedFrame
import org.opendroid.dive.core.FrameGate
import org.opendroid.dive.core.ScreenState
import java.io.ByteArrayOutputStream
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.roundToInt

internal fun cleanup(name: String, block: () -> Unit) {
    try { block() } catch (e: Exception) {
        Log.e("Dive", "Cleanup failed for " + name + " (" + e.javaClass.simpleName + ")")
    }
}

fun interface RedactionHook {
    /** Called before encoding, on a private bitmap. Throw to deny export. */
    fun redact(bitmap: Bitmap, screen: ScreenState, controls: Rect)
}

internal object DefaultMasks : RedactionHook {
    override fun redact(bitmap: Bitmap, screen: ScreenState, controls: Rect) {
        require(!screen.restricted && screen.nodes.none { it.sensitive })
        val canvas = Canvas(bitmap)
        canvas.scale(bitmap.width.toFloat() / screen.width, bitmap.height.toFloat() / screen.height)
        val paint = Paint().apply { color = Color.BLACK }
        val w = screen.width.toFloat()
        val h = screen.height.toFloat()
        canvas.drawRect(0f, 0f, w, h * .11f, paint)
        canvas.drawRect(0f, h * .87f, w, h, paint)
        canvas.drawRect(Rect(controls).apply { inset(-24, -24) }, paint)
        for (node in screen.nodes) {
            if (node.editable || node.label == "[hidden]") node.box.run {
                canvas.drawRect(Rect(left - 16, top - 16, right + 16, bottom + 16), paint)
            }
        }
    }
}

/** Only one VirtualDisplay per permission token. No attached surface while idle. */
internal class ScreenCaptureManager(
    context: Context, private val projection: MediaProjection,
    private val lost: () -> Unit, private val extraMask: RedactionHook? = null
) : AutoCloseable {
    private val size = context.displaySize()
    private val scale = minOf(1f, 960f / maxOf(size.width(), size.height()))
    private val width = (size.width() * scale).roundToInt()
    private val height = (size.height() * scale).roundToInt()
    private val density = context.resources.configuration.densityDpi
    private val handler = Handler(Looper.getMainLooper())
    private val gate = FrameGate()
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var closed = false
    private val callback = object : MediaProjection.Callback() {
        override fun onStop() { if (!closed) lost() }
        override fun onCapturedContentResize(w: Int, h: Int) {
            if (!closed && (w != size.width() || h != size.height())) lost()
        }
    }

    fun open() {
        check(display == null && !closed)
        projection.registerCallback(callback, handler)
        display = checkNotNull(projection.createVirtualDisplay("Dive review", width, height, density,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, null, null, handler))
    }

    suspend fun preview(s: ScreenState, controls: Rect): CompressedFrame? {
        require(s.needsPixels && !s.restricted && s.width == size.width() && s.height == size.height())
        if (!gate.due(SystemClock.elapsedRealtime())) return null
        check(!closed && reader == null)
        val input = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
        reader = input
        val bitmap = try {
            withTimeout(2400) {
                suspendCancellableCoroutine<Bitmap> { c ->
                    input.setOnImageAvailableListener({ source ->
                        if (c.isActive) {
                            try {
                                source.acquireLatestImage()?.use { c.resume(copyPixels(it)) }
                            } catch (e: Exception) {
                                if (c.isActive) c.resumeWithException(e)
                                else Log.w("Dive", "Frame already released")
                            }
                        }
                    }, handler)
                    checkNotNull(display).surface = input.surface
                }
            }
        } finally {
            detach()
        }
        return try {
            withContext(Dispatchers.Default) {
                DefaultMasks.redact(bitmap, s, controls)
                extraMask?.redact(bitmap, s, controls)
                val luma = IntArray(1024) { index ->
                    val p = bitmap[(index % 32) * width / 32, (index / 32) * height / 32]
                    (77 * Color.red(p) + 150 * Color.green(p) + 29 * Color.blue(p)) shr 8
                }
                if (gate.dirty(SystemClock.elapsedRealtime(), luma) == null) return@withContext null
                val bytes = ByteArrayOutputStream()
                check(bitmap.compress(Bitmap.CompressFormat.JPEG, 68, bytes))
                CompressedFrame(bytes.toByteArray(), width, height)
            }
        } finally { bitmap.recycle() }
    }
    private fun copyPixels(image: Image): Bitmap {
        val plane = image.planes.single()
        check(plane.pixelStride == 4 && image.width == width && image.height == height)
        val buffer = plane.buffer
        val row = ByteArray(width * 4)
        val pixels = IntArray(width * height)
        for (y in 0 until height) {
            buffer.position(y * plane.rowStride)
            buffer.get(row)
            for (x in 0 until width) {
                val p = 4 * x
                pixels[y * width + x] = Color.rgb(row[p].toInt() and 255,
                    row[p+1].toInt() and 255, row[p+2].toInt() and 255)
            }
        }
        return createBitmap(width, height).apply {
            setPixels(pixels, 0, width, 0, 0, width, height)
        }
    }
    private fun detach() {
        cleanup("surface") { display?.surface = null }
        cleanup("image reader") { reader?.close() }
        reader = null
    }
    override fun close() {
        if (closed) return
        closed = true
        detach()
        cleanup("virtual display") { display?.release() }
        display = null
        cleanup("projection callback") { projection.unregisterCallback(callback) }
        cleanup("media projection") { projection.stop() }
    }
}
