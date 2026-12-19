package org.opendroid.dive.core

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull

data class Prices(val inputPerMillion: Double, val outputPerMillion: Double) {
    init {
        require(inputPerMillion.isFinite() && outputPerMillion.isFinite() &&
            inputPerMillion >= 0 && outputPerMillion >= 0)
    }
    fun cost(u: Usage) = if (u.reported)
        (inputPerMillion * u.input + outputPerMillion * u.output) / 1_000_000 else null
}

data class Metric(val model: String, val millis: Long, val bytes: Int, val tokens: Usage?,
                  val usd: Double?, val outcome: String)

class Unavailable(message: String) : IOException(message)
class Refusal : Exception("Provider declined the request")

/** A router instance has one network trust boundary. Only transient failures can fail over. */
class ModelRouter(
    private val local: AgentProvider,
    private val routine: AgentProvider? = null,
    private val planner: AgentProvider? = null,
    private val rates: Map<String, Prices> = emptyMap(),
    private val timeoutMs: Long = 12000L,
    private val record: (Metric) -> Unit = {}
) {
    suspend fun next(turn: Turn, plan: Boolean = false): AgentAction {
        val redacted = if (routine != null || planner != null) Privacy.outbound(turn) else null
        val preferred = if (plan) planner ?: routine else routine ?: planner
        val order = listOfNotNull(preferred, planner, local).distinctBy { it.id }
        for (provider in order) {
            currentCoroutineContext().ensureActive()
            val remote = provider !== local
            val request = if (remote) checkNotNull(redacted) else
                turn.copy(screen = turn.screen.copy(frame = null))
            val start = System.nanoTime()
            var usage: Usage? = null
            var outcome = "invalid"
            try {
                val result = withTimeoutOrNull(timeoutMs) { provider.propose(request) }
                    ?: throw Unavailable("Timed out")
                currentCoroutineContext().ensureActive()
                usage = result.usage
                outcome = "ok"
                return result.action
            } catch (e: CancellationException) {
                outcome = "cancelled"
                throw e
            } catch (e: Unavailable) {
                outcome = "unavailable"
                if (!remote) throw e
            } finally {
                record(Metric(provider.id, (System.nanoTime() - start) / 1_000_000,
                    request.screen.frame?.jpeg?.size ?: 0, usage,
                    if (remote) usage?.let { rates[provider.id]?.cost(it) } else 0.0, outcome))
            }
        }
        error("No provider")
    }
}
