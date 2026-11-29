package mayday.infrastructure.json

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import mayday.agents.domain.model.ClaimedRun

@Serializable
data class ClaimedRunJson(val run: AgentRunJson, val delegatedToken: String? = null, val subject: JsonObject)

fun ClaimedRun.toJson() = ClaimedRunJson(run.toJson(), delegatedToken, subject.toJson())
