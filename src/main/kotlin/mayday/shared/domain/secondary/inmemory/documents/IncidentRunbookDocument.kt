package mayday.shared.domain.secondary.inmemory.documents

import kotlinx.serialization.Serializable
import mayday.incidents.domain.model.Runbook
import mayday.shared.infrastructure.json.Ts

@Serializable
data class IncidentRunbookDocument(
    val title: String,
    val body: String,
    val generatedBy: ActorDocument,
    val createdAt: Ts,
)

fun Runbook.toDocument() = IncidentRunbookDocument(
    title = title, body = body, generatedBy = generatedBy.toDocument(), createdAt = createdAt,
)

fun IncidentRunbookDocument.toDomain() = Runbook(title = title, body = body, generatedBy = generatedBy.toDomain(), createdAt = createdAt)
