package mayday.shared.infrastructure.json

import kotlinx.serialization.Serializable
import mayday.policy.domain.model.ChangeRequest
import mayday.policy.domain.model.ChangeRequestStatus
import mayday.policy.domain.model.Scope

@Serializable
data class ChangeRequestJson(
    val id: Id,
    val scope: Scope,
    val scopeId: OptionalId,
    val key: String,
    val proposedValue: String,
    val reason: String,
    val status: ChangeRequestStatus = ChangeRequestStatus.PENDING,
    val requestedBy: ActorJson,
    val createdAt: Ts,
    val decidedBy: ActorJson? = null,
    val decidedAt: Ts? = null,
    val decisionNote: String = "",
)

fun ChangeRequest.toJson() =
    ChangeRequestJson(
        id = id,
        scope = scope,
        scopeId = scopeId,
        key = key,
        proposedValue = proposedValue,
        reason = reason,
        status = status,
        requestedBy = requestedBy.toJson(),
        createdAt = createdAt,
        decidedBy = decidedBy?.toJson(),
        decidedAt = decidedAt,
        decisionNote = decisionNote,
    )
