package mayday.shared.domain.secondary.inmemory.documents

import kotlinx.serialization.Serializable
import mayday.policy.domain.model.ChangeRequest
import mayday.policy.domain.model.ChangeRequestStatus
import mayday.policy.domain.model.ORG_ID
import mayday.policy.domain.model.Scope
import mayday.shared.infrastructure.json.Id
import mayday.shared.infrastructure.json.Ts
import java.util.UUID

@Serializable
data class ChangeRequestDocument(
    val id: Id,
    val scope: Scope,
    /** [ORG_ID] for the organization. */
    val scopeId: String,
    val key: String,
    val proposedValue: String,
    val reason: String,
    val status: ChangeRequestStatus = ChangeRequestStatus.PENDING,
    val requestedBy: ActorDocument,
    val createdAt: Ts,
    val decidedBy: ActorDocument? = null,
    val decidedAt: Ts? = null,
    val decisionNote: String = "",
)

fun ChangeRequest.toDocument() =
    ChangeRequestDocument(
        id = id,
        scope = scope,
        scopeId = scopeId?.toString() ?: ORG_ID,
        key = key,
        proposedValue = proposedValue,
        reason = reason,
        status = status,
        requestedBy = requestedBy.toDocument(),
        createdAt = createdAt,
        decidedBy = decidedBy?.toDocument(),
        decidedAt = decidedAt,
        decisionNote = decisionNote,
    )

fun ChangeRequestDocument.toDomain() =
    ChangeRequest(
        id = id,
        scope = scope,
        scopeId = scopeId.takeIf { it != ORG_ID }?.let(UUID::fromString),
        key = key,
        proposedValue = proposedValue,
        reason = reason,
        status = status,
        requestedBy = requestedBy.toDomain(),
        createdAt = createdAt,
        decidedBy = decidedBy?.toDomain(),
        decidedAt = decidedAt,
        decisionNote = decisionNote,
    )
