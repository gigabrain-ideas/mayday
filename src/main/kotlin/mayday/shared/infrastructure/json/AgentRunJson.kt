package mayday.shared.infrastructure.json

import kotlinx.serialization.Serializable
import mayday.agents.domain.model.AgentAction
import mayday.agents.domain.model.AgentRun
import mayday.agents.domain.model.RunStatus
import mayday.agents.domain.model.RunTrigger
import mayday.agents.domain.model.SubjectKind

@Serializable
data class AgentRunJson(
    val id: Id,
    val agentId: Id,
    val agentName: String,
    val action: AgentAction,
    val subjectKind: SubjectKind,
    val subjectId: Id,
    val subjectLabel: String,
    val status: RunStatus = RunStatus.QUEUED,
    val trigger: RunTrigger,
    val requestedBy: ActorJson,
    val onBehalfOf: OptionalId = null,
    val prompt: String = "",
    val output: String = "",
    val error: String = "",
    val createdAt: Ts,
    val startedAt: Ts? = null,
    val finishedAt: Ts? = null,
    val traceId: String = "",
    val requiresApproval: Boolean = false,
    val approvedBy: ActorJson? = null,
    val approvedAt: Ts? = null,
    val alertId: OptionalId = null,
    val runbookId: OptionalId = null,
    val runbookTitle: String = "",
    val raisedAt: Ts? = null,
    val version: Long = 1,
    val finished: Boolean = false,
)

fun AgentRun.toJson() =
    AgentRunJson(
        id = id,
        agentId = agentId,
        agentName = agentName,
        action = action,
        subjectKind = subjectKind,
        subjectId = subjectId,
        subjectLabel = subjectLabel,
        status = status,
        trigger = trigger,
        requestedBy = requestedBy.toJson(),
        onBehalfOf = onBehalfOf,
        prompt = prompt,
        output = output,
        error = error,
        createdAt = createdAt,
        startedAt = startedAt,
        finishedAt = finishedAt,
        traceId = traceId,
        requiresApproval = requiresApproval,
        approvedBy = approvedBy?.toJson(),
        approvedAt = approvedAt,
        alertId = alertId,
        runbookId = runbookId,
        runbookTitle = runbookTitle,
        raisedAt = raisedAt,
        version = version,
        finished = status.terminal,
    )
