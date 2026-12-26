package mayday.shared.infrastructure.json

import kotlinx.serialization.Serializable
import mayday.policy.domain.model.Scope
import mayday.runbooks.domain.model.Runbook
import mayday.runbooks.domain.model.RunbookAutonomy
import mayday.runbooks.domain.model.RunbookPermissions
import mayday.runbooks.domain.model.RunbookStatus

@Serializable
data class RunbookJson(
    val id: Id,
    val teamIds: List<Id> = emptyList(),
    val title: String,
    val body: String,
    val match: AlertMatchJson,
    val allowedTools: List<String> = emptyList(),
    val status: RunbookStatus = RunbookStatus.DRAFT,
    val approvedBy: ActorJson? = null,
    val approvedAt: Ts? = null,
    val revokedBy: ActorJson? = null,
    val revokedAt: Ts? = null,
    val createdBy: ActorJson,
    val createdAt: Ts,
    val updatedAt: Ts,
    val version: Long = 1,
    val proposedByTeam: OptionalId = null,
    val amendedByTeam: OptionalId = null,
    val proposerApproval: RunbookApprovalJson? = null,
    val amenderApproval: RunbookApprovalJson? = null,
    val canEdit: Boolean? = null,
    val canApprove: Boolean? = null,
    val canRevoke: Boolean? = null,
)

@Serializable
data class RunbookAutonomyJson(
    val on: Boolean,
    val lockedBy: Scope? = null,
)

fun RunbookAutonomy.toJson() = RunbookAutonomyJson(on, lockedBy)

@Serializable
data class RunbookApprovalJson(
    val userId: Id,
    val at: Ts,
)

fun Runbook.toJson(can: RunbookPermissions? = null) =
    RunbookJson(
        id = id,
        teamIds = teamIds,
        title = title,
        body = body,
        match = match.toJson(),
        allowedTools = allowedTools,
        status = status,
        approvedBy = approvedBy?.toJson(),
        approvedAt = approvedAt,
        revokedBy = revokedBy?.toJson(),
        revokedAt = revokedAt,
        createdBy = createdBy.toJson(),
        createdAt = createdAt,
        updatedAt = updatedAt,
        version = version,
        proposedByTeam = proposedByTeam,
        amendedByTeam = amendedByTeam,
        proposerApproval =
            proposerApproval?.let {
                RunbookApprovalJson(it.userId, it.at)
            },
        amenderApproval = amenderApproval?.let { RunbookApprovalJson(it.userId, it.at) },
        canEdit = can?.edit,
        canApprove = can?.approve,
        canRevoke = can?.revoke,
    )
