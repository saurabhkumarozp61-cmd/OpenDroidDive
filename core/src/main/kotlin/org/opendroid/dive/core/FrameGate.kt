package org.opendroid.dive.core

/** Samples a fixed luma grid. Small changes are accumulated against the last accepted grid. */
class FrameGate(private val intervalMs: Long = 2000L) {
    private var previous: IntArray? = null
    private var last = -1L
    fun due(now: Long) = last < 0 || now - last >= intervalMs

    fun dirty(now: Long, grid: IntArray): Box? {
        require(grid.size == 32 * 32)
        if (!due(now)) return null
        val old = previous
        var x0 = 32
        var y0 = 32
        var x1 = 0
        var y1 = 0
        var count = 0
        grid.forEachIndexed { i, value ->
            if (old == null || kotlin.math.abs(value - old[i]) >= 16) {
                val x = i % 32
                val y = i / 32
                x0 = minOf(x0, x)
                y0 = minOf(y0, y)
                x1 = maxOf(x1, x + 1)
                y1 = maxOf(y1, y + 1)
                count++
            }
        }
        if (count < 11) return null
        previous = grid.copyOf()
        last = now
        return Box(x0, y0, x1, y1)
    }
}
