package mayday.shared.infrastructure.json

import kotlinx.serialization.Serializable
import mayday.incidents.domain.model.Runbook

@Serializable
data class IncidentRunbookJson(
    val title: String,
    val body: String,
    val generatedBy: ActorJson,
    val createdAt: Ts,
)

fun Runbook.toJson() = IncidentRunbookJson(title = title, body = body, generatedBy = generatedBy.toJson(), createdAt = createdAt)
