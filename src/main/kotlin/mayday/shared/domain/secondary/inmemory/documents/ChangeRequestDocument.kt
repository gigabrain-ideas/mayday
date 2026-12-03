package mayday.shared.domain.secondary.inmemory.documents

import kotlinx.serialization.Serializable
import mayday.shared.infrastructure.json.Ts
import mayday.policy.domain.model.ChangeRequest
import mayday.policy.domain.model.ChangeRequestStatus
import mayday.policy.domain.model.Scope

@Serializable
data class ChangeRequestDocument(
    val id: String,
    val scope: Scope,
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

fun ChangeRequest.toDocument() = ChangeRequestDocument(
    id = id, scope = scope, scopeId = scopeId, key = key, proposedValue = proposedValue, reason = reason, status = status,
    requestedBy = requestedBy.toDocument(), createdAt = createdAt, decidedBy = decidedBy?.toDocument(), decidedAt = decidedAt,
    decisionNote = decisionNote,
)

fun ChangeRequestDocument.toDomain() = ChangeRequest(
    id = id, scope = scope, scopeId = scopeId, key = key, proposedValue = proposedValue, reason = reason, status = status,
    requestedBy = requestedBy.toDomain(), createdAt = createdAt, decidedBy = decidedBy?.toDomain(), decidedAt = decidedAt,
    decisionNote = decisionNote,
)
