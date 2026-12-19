package org.opendroid.dive

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.opendroid.dive.core.*

class CoreTest {
    private val pkg = "org.opendroid.practice"
    private val blue = UiNode(0, null, "Button", "Blue", Box(10,20,90,65), clickable = true)
    private val screen = ScreenState(pkg, 4, 100, 200, listOf(blue))
    private val turn = Turn("Tap Blue", Mode.EXECUTE, screen)
    private val tap = AgentAction.Tap(0)
    private val policy = SafetyPolicy(PackageGate(pkg))

    @Test fun tenVariants() {
        val cases = listOf(
            """{"type":"tap","node":0}""", """{"type":"long_press","node":1}""",
            """{"type":"scroll","node":3,"direction":"up"}""",
            """{"type":"type","node":0,"text":"sample"}""",
            """{"type":"home"}""", """{"type":"back"}""",
            """{"type":"highlight_rect","left":1,"top":2,"right":3,"bottom":4,"caption":"look"}""",
            """{"type":"draw_path","points":[{"x":1,"y":2},{"x":3,"y":4}],"caption":"guide"}""",
            """{"type":"ask_confirmation","question":"Which one?"}""",
            """{"type":"done","message":"Finished"}"""
        )
        assertEquals(10, cases.map { ActionSchema.decode("""{"action":$it}""")::class }.distinct().size)
    }
    @Test fun invalidPayloadsFailClosed() {
        val cases = listOf(
            """{"type":"tap","node":"0"}""", """{"type":"tap","node":-1}""",
            """{"type":"tap","node":0,"node":1}""", """{"type":"tap","node":120}""",
            """{"type":"tap","node":0,"approved":true}""", """{"type":"shell"}""",
            """{"type":"tap"}""", """{"type":"scroll","node":0,"direction":"sideways"}""",
            """{"type":"type","node":1,"text":"\u202eabc"}""",
            """{"type":"draw_path","points":[],"caption":"none"}"""
        )
        for (raw in cases) assertThrows(Exception::class.java) { ActionSchema.decode("""{"action":$raw}""") }
        assertThrows(Exception::class.java) { ActionSchema.decode("""{"action":{"type":"home"}}{}""") }
    }
    @Test fun coachNeverExecutes() {
        for (a in listOf(tap, AgentAction.Back, AgentAction.Home, AgentAction.AskConfirmation("Approve?")))
            assertTrue(policy.decide(turn.copy(mode = Mode.COACH), a) is Decision.Guide)
    }
    @Test fun askIsNeverAnApproval() {
        assertTrue(policy.decide(turn, AgentAction.AskConfirmation("yes?")) is Decision.Guide)
        assertFalse(Approval(turn, AgentAction.Done("ok"), 0).consume(1, screen, policy))
    }
    @Test fun approvalIsFreshSingleUseAndBoundToTree() {
        val token = Approval(turn, tap, 10)
        assertTrue(token.consume(11, screen, policy))
        assertFalse(token.consume(11, screen, policy))
        assertFalse(Approval(turn, tap, 0).consume(15000, screen, policy))
        assertFalse(Approval(turn, tap, 0).consume(100, screen.copy(windowId = 5), policy))
        assertFalse(Approval(turn, tap, 0).consume(100, screen.copy(nodes = listOf(blue.copy(label = "Pay"))), policy))
        assertFalse(Approval(turn, tap, 0).consume(100, screen.copy(packageName = "other.app"), policy))
    }
    @Test fun highRiskRequiresTakeover() {
        for (word in listOf("Pay", "Send", "Delete", "Allow", "OTP", "Password", "UPI", "भुगतान")) {
            val s = screen.copy(nodes = listOf(blue.copy(label = word)))
            assertTrue(word, policy.decide(turn.copy(screen = s), tap) is Decision.HandOff)
        }
        assertTrue(policy.decide(turn, AgentAction.Tap(12)) is Decision.HandOff)
        assertTrue(policy.decide(turn, AgentAction.HighlightRect(Box(0,1,2,300), "bad")) is Decision.HandOff)
    }
    @Test fun denyBeatsAllow() {
        assertFalse(PackageGate(pkg, setOf(pkg)).allows(pkg))
        assertFalse(PackageGate("com.android.settings").allows("com.android.settings"))
        assertFalse(PackageGate("org.opendroid.dive").allows("org.opendroid.dive"))
        assertFalse(PackageGate(pkg).allows(pkg + ".other"))
    }
    @Test fun privacyBeforeRoute() {
        val redacted = Privacy.outbound(turn.copy(screen = screen.copy(nodes = listOf(
            blue.copy(editable = true, label = "secret text"), blue.copy(id = 1, label = "user@example.com")
        ))))
        assertTrue(redacted.screen.nodes.all { it.label == "[hidden]" })
        assertThrows(IllegalArgumentException::class.java) { Privacy.outbound(turn.copy(goal = "OTP 123456")) }
        assertThrows(IllegalArgumentException::class.java) {
            Privacy.outbound(turn.copy(screen = screen.copy(frame = CompressedFrame(byteArrayOf(1), 1, 1))))
        }
    }
    @Test fun diffGridAndTime() {
        val gate = FrameGate()
        val pixels = IntArray(1024)
        assertEquals(Box(0,0,32,32), gate.dirty(0, pixels))
        assertNull(gate.dirty(2000, pixels))
        pixels.fill(250, 0, 10)
        assertNull(gate.dirty(2200, pixels))
        pixels[10] = 250
        assertEquals(Box(0,0,11,1), gate.dirty(2300, pixels))
        pixels.fill(80)
        assertNull(gate.dirty(2400, pixels))
    }

    private fun provider(name: String, response: suspend () -> Proposal) = object : AgentProvider {
        override val id = name
        override suspend fun propose(turn: Turn) = response()
    }
    @Test fun fallbackAndUsage() = runBlocking {
        val metrics = mutableListOf<Metric>()
        val router = ModelRouter(provider("local") { error("unexpected") },
            provider("fast") { throw Unavailable("busy") },
            provider("plan") { Proposal(tap, Usage(100,20,true)) },
            mapOf("plan" to Prices(1.0, 5.0)), record = { metrics.add(it) })
        assertEquals(tap, router.next(turn))
        assertEquals(listOf("unavailable","ok"), metrics.map { it.outcome })
        assertEquals(.0002, metrics.last().usd!!, 1e-9)
    }
    @Test fun cancellationDoesNotRetry() = runBlocking {
        var calls = 0
        val entered = CompletableDeferred<Unit>()
        val router = ModelRouter(provider("local") { calls++; Proposal(tap) },
            provider("fast") { entered.complete(Unit); awaitCancellation() })
        val job = launch { router.next(turn) }
        entered.await()
        job.cancelAndJoin()
        assertEquals(0, calls)
    }
    @Test fun refusalCannotFallback() {
        val router = ModelRouter(provider("local") { Proposal(tap) }, provider("remote") { throw Refusal() })
        assertThrows(Refusal::class.java) { runBlocking { router.next(turn) } }
    }
}
