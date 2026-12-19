package org.opendroid.dive

import org.opendroid.dive.core.*
import org.opendroid.dive.providers.*

enum class Route(val title: String) { LOCAL("Offline"), OSS("Self-hosted"), CLOUD("OpenAI") }
data class SessionConfig(
    val gate: PackageGate, val mode: Mode, val goal: String, val route: Route,
    val edge: Edge?, val routine: String, val planner: String, val structured: Boolean,
    val voiceCloud: Boolean, val speak: Boolean,
    val prices: Prices? = null, val plannerPrices: Prices? = null
) {
    init {
        require(gate.allows(gate.target))
        require(goal.isNotBlank() && goal.length <= 240 && !Privacy.mask(goal))
        if (route != Route.LOCAL) require(edge != null && routine.isNotBlank())
        require(!voiceCloud || route == Route.CLOUD)
    }
    fun router(log: (Metric) -> Unit): ModelRouter {
        fun adapter(model: String): AgentProvider? = when (route) {
            Route.LOCAL -> null
            Route.OSS -> OpenAiCompatibleOssAdapter(checkNotNull(edge), model, structured)
            Route.CLOUD -> OpenAiResponsesAdapter(checkNotNull(edge), model)
        }
        val fast = adapter(routine)
        val plan = planner.takeIf(String::isNotBlank)?.let(::adapter)
        val costs = buildMap {
            if (fast != null && prices != null) put(fast.id, prices)
            if (plan != null && plannerPrices != null) put(plan.id, plannerPrices)
        }
        return ModelRouter(LocalAdapter(), fast, plan, costs, record = log)
    }
}
