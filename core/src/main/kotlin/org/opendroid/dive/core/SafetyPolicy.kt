package org.opendroid.dive.core

import java.util.Locale

object Privacy {
    private val privateText = Regex(
        """(?i)\b(otp|pin|password|passcode|passkey|one[- ]time|verification code|cvv|authenticat\w*|biometric\w*|sign in|log in|login|two.factor|secret|access token|api key)\b|पासवर्ड|ओटीपी|पिन|\d{4,}"""
    )
    private val contact = Regex("""(?i)\S+@\S+|\+?\d[\d ()-]{7,}\d|https?://\S+""")
    fun secret(value: String) = privateText.containsMatchIn(value)
    fun mask(value: String) = secret(value) || contact.containsMatchIn(value) || !safeDisplay(value)
    fun outbound(turn: Turn): Turn {
        require(!turn.screen.restricted && !mask(turn.goal)) { "Private context" }
        val s = turn.screen
        require(s.nodes.none { it.sensitive })
        require(s.frame == null || s.needsPixels)
        return turn.copy(screen = s.copy(nodes = s.nodes.map {
            if (it.editable || mask(it.label)) it.copy(label = "[hidden]") else it
        }), history = turn.history.filterNot(::mask))
    }
}

class PackageGate(val target: String, private val blocked: Set<String> = emptySet()) {
    private val protected = Regex(
        """(?i)(^|\.)(android|systemui|settings|permissioncontroller|packageinstaller|inputmethod|keychain|authenticator|wallet|bank|passwordmanager|launcher\w*)(\.|$)"""
    )
    fun allows(pkg: String): Boolean = pkg == target && pkg !in blocked &&
        pkg != "org.opendroid.dive" && !pkg.startsWith("com.android.") &&
        !pkg.startsWith("com.google.android.permissioncontroller") &&
        !protected.containsMatchIn(pkg.removePrefix("com.google.android.")) &&
        pkg.matches(Regex("""[a-zA-Z][\w]*(\.[a-zA-Z][\w]*)+"""))
}

sealed interface Decision {
    data class Guide(val caption: String, val box: Box? = null, val path: List<Point> = emptyList()) : Decision
    data class Review(val summary: String, val box: Box?) : Decision
    data class HandOff(val reason: String) : Decision
    data class Finish(val message: String) : Decision
}

class SafetyPolicy(private val apps: PackageGate) {
    private val highRisk = Regex(
        """(?i)\b(pay\w*|purchase|buy|checkout|transfer|upi|send\w*|submit|post|publish|delete\w*|remove|erase|uninstall|grant|allow|permission\w*|confirm|authorize|approve|install|subscribe|order|share|reset|agree)\b|भेज|हटा|मिटा|भुगतान|अनुमति|खरीद"""
    )

    fun inspect(s: ScreenState): Boolean = apps.allows(s.packageName) && !s.restricted &&
        s.width in 1..16384 && s.height in 1..16384 && s.nodes.size <= 120 &&
        s.nodes.none { it.sensitive || Privacy.secret(it.label) }

    fun decide(turn: Turn, action: AgentAction): Decision {
        val s = turn.screen
        fun stop(reason: String) = Decision.HandOff(reason)
        if (!inspect(s) || Privacy.secret(turn.goal)) return stop("Sensitive or unsupported screen")
        val node = s.target(action)
        if (action is AgentAction.Target && (node == null || !node.enabled ||
            !node.box.within(s.width, s.height))) return stop("Target unavailable")
        val verb = when (action) {
            is AgentAction.Done -> return Decision.Finish(action.message)
            is AgentAction.AskConfirmation -> return Decision.Guide("Question · " + action.question)
            is AgentAction.HighlightRect -> return if (action.box.within(s.width, s.height))
                Decision.Guide(action.caption, action.box) else stop("Invalid rectangle")
            is AgentAction.DrawPath -> return if (action.points.size in 2..32 && action.points.all {
                it.x in 0 until s.width && it.y in 0 until s.height
            }) Decision.Guide(action.caption, path = action.points) else stop("Invalid path")
            is AgentAction.Tap -> if (node!!.clickable) "Tap" else return stop("Cannot tap")
            is AgentAction.LongPress -> if (node!!.longClickable) "Long press" else return stop("Cannot hold")
            is AgentAction.Type -> if (node!!.editable && !Privacy.mask(action.text) &&
                action.text.length in 1..80) "Replace text with “" + action.text + "”"
                else return stop("Use the keyboard yourself")
            is AgentAction.Scroll -> if (!node!!.scrollable) return stop("Cannot scroll")
                else if (action.down) "Scroll down" else "Scroll up"
            AgentAction.Back -> "System back"
            AgentAction.Home -> "Go home"
        }
        val label = node?.let {
            val name = it.label.ifBlank { it.role }.take(48)
            " · #"+it.id+" “"+name+"”"
        }.orEmpty()
        val summary = verb + label
        if (turn.mode == Mode.COACH) return Decision.Guide(summary, node?.box)
        if (!safeDisplay(summary) || highRisk.containsMatchIn(summary + " " + turn.goal) ||
            s.nodes.any { highRisk.containsMatchIn(it.label.lowercase(Locale.ROOT)) })
            return stop("High-risk screen. Complete this step yourself.")
        if (s.opaqueContent && action is AgentAction.Target)
            return stop("Custom content requires manual control")
        return Decision.Review(summary, node?.box)
    }
}

/** One-use approval tied to the exact decision. Only the UI owns this object. */
class Approval(private val turn: Turn, private val action: AgentAction, private val issued: Long) {
    private var consumed = false
    @Synchronized
    fun consume(now: Long, actual: ScreenState, policy: SafetyPolicy): Boolean {
        if (consumed) return false
        consumed = true
        return now - issued in 0L..14999L && actual.sameTree(turn.screen) &&
            policy.decide(turn, action) is Decision.Review
    }
}
