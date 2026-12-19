package org.opendroid.dive.providers

import org.opendroid.dive.core.*
import java.util.Locale

class MockReplayAdapter(script: List<String>) : AgentProvider {
    override val id = "replay"
    private val actions = ArrayDeque(script.map(ActionSchema::decode))
    override suspend fun propose(turn: Turn) = Proposal(actions.removeFirst())
}

/** Deliberately small offline grammar. No invented nodes, silent submits or keyboard events. */
class LocalAdapter : AgentProvider {
    override val id = "offline"
    private var last: Pair<Turn, Proposal>? = null
    override suspend fun propose(turn: Turn): Proposal {
        last?.let { if (it.first == turn) return it.second }
        val result = Proposal(match(turn), Usage(reported = true))
        last = turn to result
        return result
    }
    private fun match(t: Turn): AgentAction {
        if (t.history.isNotEmpty()) return AgentAction.Done("One offline step finished")
        val goal = t.goal.trim().lowercase(Locale.ROOT)
        val nodes = t.screen.nodes.filter { it.enabled && !it.sensitive }
        fun clarify() = AgentAction.AskConfirmation("Use Edit and name one visible control")
        when (goal) {
            "back", "go back" -> return AgentAction.Back
            "home", "go home" -> return AgentAction.Home
            "scroll down", "scroll up" -> return nodes.singleOrNull { it.scrollable }?.let {
                AgentAction.Scroll(it.id, goal.endsWith("down"))
            } ?: clarify()
        }
        if (goal.startsWith("type ")) return nodes.singleOrNull { it.editable }?.let {
            AgentAction.Type(it.id, t.goal.trim().drop(5))
        } ?: clarify()
        val hold = goal.startsWith("long press ")
        val term = goal.replaceFirst(Regex("^(tap|press|open|long press|highlight|find) +"), "")
        val matches = nodes.filter { it.label.equals(term, true) }
        val n = matches.singleOrNull() ?: return clarify()
        if (goal.startsWith("highlight ") || goal.startsWith("find "))
            return AgentAction.HighlightRect(n.box, "Here · " + n.label)
        val target = generateSequence(n) { item -> nodes.firstOrNull { it.id == item.parent } }
            .take(12).firstOrNull { if (hold) it.longClickable else it.clickable }
            ?: return AgentAction.HighlightRect(n.box, "Here · " + n.label)
        return if (hold) AgentAction.LongPress(target.id) else AgentAction.Tap(target.id)
    }
}
