package mayday.shared.domain.secondary.inmemory.documents

import kotlinx.serialization.Serializable
import mayday.runbooks.domain.model.Runbook
import mayday.runbooks.domain.model.RunbookApproval
import mayday.runbooks.domain.model.RunbookStatus
import mayday.shared.infrastructure.json.Id
import mayday.shared.infrastructure.json.Ts

@Serializable
data class RunbookDocument(
    val id: Id,
    /** Journals before many teams per item hold only this. */
    val teamId: Id? = null,
    val teamIds: List<Id> = emptyList(),
    val title: String,
    val body: String,
    val match: AlertMatchDocument,
    val allowedTools: List<String> = emptyList(),
    val status: RunbookStatus = RunbookStatus.DRAFT,
    val approvedBy: ActorDocument? = null,
    val approvedAt: Ts? = null,
    val revokedBy: ActorDocument? = null,
    val revokedAt: Ts? = null,
    val createdBy: ActorDocument,
    val createdAt: Ts,
    val updatedAt: Ts,
    val proposedByTeam: Id? = null,
    /** Journals before two-team approval hold none: an approved runbook was amended by its first team. */
    val amendedByTeam: Id? = null,
    val proposerApproval: RunbookApprovalDocument? = null,
    val amenderApproval: RunbookApprovalDocument? = null,
    val version: Long = 1,
)

@Serializable
data class RunbookApprovalDocument(
    val userId: Id,
    val at: Ts,
)

fun Runbook.toDocument() =
    RunbookDocument(
        id = id,
        teamIds = teamIds,
        title = title,
        body = body,
        match = match.toDocument(),
        allowedTools = allowedTools,
        status = status,
        approvedBy = approvedBy?.toDocument(),
        approvedAt = approvedAt,
        revokedBy = revokedBy?.toDocument(),
        revokedAt = revokedAt,
        createdBy = createdBy.toDocument(),
        createdAt = createdAt,
        updatedAt = updatedAt,
        version = version,
        proposedByTeam = proposedByTeam,
        amendedByTeam = amendedByTeam,
        proposerApproval =
            proposerApproval?.let {
                RunbookApprovalDocument(it.userId, it.at)
            },
        amenderApproval = amenderApproval?.let { RunbookApprovalDocument(it.userId, it.at) },
    )

fun RunbookDocument.toDomain() =
    Runbook(
        id = id,
        teamIds =
            teamIds.ifEmpty {
                listOfNotNull(teamId)
            },
        title = title,
        body = body,
        match = match.toDomain(),
        allowedTools = allowedTools,
        status = status,
        approvedBy = approvedBy?.toDomain(),
        approvedAt = approvedAt,
        revokedBy = revokedBy?.toDomain(),
        revokedAt = revokedAt,
        createdBy = createdBy.toDomain(),
        createdAt = createdAt,
        updatedAt = updatedAt,
        version = version,
        proposedByTeam = proposedByTeam,
        amendedByTeam =
            amendedByTeam ?: teamIds.ifEmpty { listOfNotNull(teamId) }.first().takeIf { status != RunbookStatus.DRAFT },
        proposerApproval =
            proposerApproval?.let {
                RunbookApproval(it.userId, it.at)
            },
        amenderApproval = amenderApproval?.let { RunbookApproval(it.userId, it.at) },
    )
