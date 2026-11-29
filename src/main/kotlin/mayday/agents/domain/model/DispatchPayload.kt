package mayday.agents.domain.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

@Serializable
data class DispatchPayload(
    val event: String,
    val run: AgentRun,
    val maydayUrl: String,
    val mcpUrl: String,
    val delegatedToken: String? = null,
    val subject: JsonObject,
)
