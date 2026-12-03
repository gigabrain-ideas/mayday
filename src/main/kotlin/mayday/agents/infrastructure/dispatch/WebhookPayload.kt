package mayday.agents.infrastructure.dispatch

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import mayday.agents.domain.model.RunDispatch
import mayday.shared.infrastructure.json.AgentRunJson
import mayday.shared.infrastructure.json.toJson

/** The body of a push delivery. */
@Serializable
data class WebhookPayload(
    val event: String,
    val run: AgentRunJson,
    val maydayUrl: String,
    val mcpUrl: String,
    val delegatedToken: String? = null,
    val subject: JsonObject,
    val instructions: String = "",
    val task: String = "",
)

fun RunDispatch.toPayload() = WebhookPayload(event, run.toJson(), maydayUrl, mcpUrl, delegatedToken, subject.toJson(), instructions, task)
