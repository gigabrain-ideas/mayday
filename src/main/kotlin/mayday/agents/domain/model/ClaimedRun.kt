package mayday.agents.domain.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

@Serializable
data class ClaimedRun(val run: AgentRun, val delegatedToken: String? = null, val subject: JsonObject)
