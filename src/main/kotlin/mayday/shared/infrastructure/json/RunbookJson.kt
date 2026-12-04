package mayday.shared.infrastructure.json

import kotlinx.serialization.Serializable
import mayday.runbooks.domain.model.Runbook
import mayday.runbooks.domain.model.RunbookStatus

@Serializable
data class RunbookJson(
    val id: String,
    val teamIds: List<String> = emptyList(),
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
    val proposedByTeam: String? = null,
    val amendedByTeam: String? = null,
    val proposerApproval: RunbookApprovalJson? = null,
    val amenderApproval: RunbookApprovalJson? = null,
)

@Serializable
data class RunbookApprovalJson(
    val userId: String,
    val at: Ts,
)

fun Runbook.toJson() =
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
    )
