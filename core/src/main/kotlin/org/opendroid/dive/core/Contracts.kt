package org.opendroid.dive.core

data class Point(val x: Int, val y: Int)
data class Box(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width get() = right - left
    val height get() = bottom - top
    fun within(w: Int, h: Int) = left >= 0 && top >= 0 && right <= w && bottom <= h &&
        right > left && bottom > top
}

sealed interface AgentAction {
    sealed interface Target : AgentAction { val node: Int }
    data class Tap(override val node: Int) : Target
    data class LongPress(override val node: Int) : Target
    data class Scroll(override val node: Int, val down: Boolean) : Target
    data class Type(override val node: Int, val text: String) : Target
    data object Back : AgentAction
    data object Home : AgentAction
    data class HighlightRect(val box: Box, val caption: String) : AgentAction
    data class DrawPath(val points: List<Point>, val caption: String) : AgentAction
    data class AskConfirmation(val question: String) : AgentAction
    data class Done(val message: String) : AgentAction
}

enum class Mode { COACH, EXECUTE }
data class UiNode(
    val id: Int, val parent: Int?, val role: String, val label: String, val box: Box,
    val enabled: Boolean = true, val clickable: Boolean = false, val longClickable: Boolean = false,
    val editable: Boolean = false, val scrollable: Boolean = false,
    val sensitive: Boolean = false, val checked: Boolean? = null
)
data class CompressedFrame(val jpeg: ByteArray, val width: Int, val height: Int) {
    init { require(jpeg.size in 1..163840 && width in 1..960 && height in 1..960) }
}
data class ScreenState(
    val packageName: String, val windowId: Int, val width: Int, val height: Int,
    val nodes: List<UiNode>, val frame: CompressedFrame? = null,
    val opaqueContent: Boolean = false, val restricted: Boolean = false
) {
    val needsPixels get() = opaqueContent || nodes.none { it.label.isNotBlank() || it.editable }
    fun sameTree(other: ScreenState) = copy(frame = null) == other.copy(frame = null)
    fun target(action: AgentAction) = (action as? AgentAction.Target)?.let { a ->
        nodes.singleOrNull { it.id == a.node }
    }
}

data class Turn(val goal: String, val mode: Mode, val screen: ScreenState,
                val history: List<String> = emptyList())
data class Usage(val input: Long = 0, val output: Long = 0, val reported: Boolean = false)
data class Proposal(val action: AgentAction, val usage: Usage = Usage())
interface AgentProvider {
    val id: String
    suspend fun propose(turn: Turn): Proposal
}

interface VoicePipeline {
    /** A collector owns microphone lifetime. Cancellation must release the input. */
    fun events(): kotlinx.coroutines.flow.Flow<Speech>
}
sealed interface Speech {
    data object Started : Speech
    data class Partial(val text: String) : Speech
    data class Final(val text: String) : Speech
}
fun interface SpeechOutput { fun say(text: String) }
