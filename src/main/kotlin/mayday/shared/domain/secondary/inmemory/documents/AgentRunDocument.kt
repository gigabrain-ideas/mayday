package mayday.shared.domain.secondary.inmemory.documents

import kotlinx.serialization.Serializable
import mayday.agents.domain.model.AgentAction
import mayday.agents.domain.model.AgentRun
import mayday.agents.domain.model.RunStatus
import mayday.agents.domain.model.RunTrigger
import mayday.agents.domain.model.SubjectKind
import mayday.shared.infrastructure.json.Id
import mayday.shared.infrastructure.json.Ts

@Serializable
data class AgentRunDocument(
    val id: Id,
    val agentId: Id,
    val agentName: String,
    val action: AgentAction,
    val subjectKind: SubjectKind,
    val subjectId: Id,
    val subjectLabel: String,
    val status: RunStatus = RunStatus.QUEUED,
    val trigger: RunTrigger,
    val requestedBy: ActorDocument,
    val onBehalfOf: Id? = null,
    val prompt: String = "",
    val output: String = "",
    val error: String = "",
    val createdAt: Ts,
    val startedAt: Ts? = null,
    val lastReportAt: Ts? = null,
    val finishedAt: Ts? = null,
    val traceId: String = "",
    val requiresApproval: Boolean = false,
    val approvedBy: ActorDocument? = null,
    val approvedAt: Ts? = null,
    val alertId: Id? = null,
    val runbookId: Id? = null,
    val runbookTitle: String = "",
    val raisedAt: Ts? = null,
    val delegationId: String? = null,
    val delegatedTokenSealed: String = "",
    val version: Long = 1,
)

fun AgentRun.toDocument() =
    AgentRunDocument(
        id = id,
        agentId = agentId,
        agentName = agentName,
        action = action,
        subjectKind = subjectKind,
        subjectId = subjectId,
        subjectLabel = subjectLabel,
        status = status,
        trigger = trigger,
        requestedBy = requestedBy.toDocument(),
        onBehalfOf = onBehalfOf,
        prompt = prompt,
        output = output,
        error = error,
        createdAt = createdAt,
        startedAt = startedAt,
        lastReportAt = lastReportAt,
        finishedAt = finishedAt,
        traceId = traceId,
        requiresApproval = requiresApproval,
        approvedBy = approvedBy?.toDocument(),
        approvedAt = approvedAt,
        alertId = alertId,
        runbookId = runbookId,
        runbookTitle = runbookTitle,
        raisedAt = raisedAt,
        delegationId = delegationId,
        delegatedTokenSealed = delegatedTokenSealed,
        version = version,
    )

fun AgentRunDocument.toDomain() =
    AgentRun(
        id = id,
        agentId = agentId,
        agentName = agentName,
        action = action,
        subjectKind = subjectKind,
        subjectId = subjectId,
        subjectLabel = subjectLabel,
        status = status,
        trigger = trigger,
        requestedBy = requestedBy.toDomain(),
        onBehalfOf = onBehalfOf,
        prompt = prompt,
        output = output,
        error = error,
        createdAt = createdAt,
        startedAt = startedAt,
        lastReportAt = lastReportAt,
        finishedAt = finishedAt,
        traceId = traceId,
        requiresApproval = requiresApproval,
        approvedBy = approvedBy?.toDomain(),
        approvedAt = approvedAt,
        alertId = alertId,
        runbookId = runbookId,
        runbookTitle = runbookTitle,
        raisedAt = raisedAt,
        delegationId = delegationId,
        delegatedTokenSealed = delegatedTokenSealed,
        version = version,
    )
