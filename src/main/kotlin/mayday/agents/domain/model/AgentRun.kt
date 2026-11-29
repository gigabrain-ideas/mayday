package mayday.agents.domain.model

import kotlinx.serialization.Serializable
import mayday.shared.domain.model.Actor
import mayday.shared.domain.model.Ts

@Serializable
data class AgentRun(
    val id: String,
    val agentId: String,
    val agentName: String,
    val action: AgentAction,
    val subjectKind: SubjectKind,
    val subjectId: String,
    val subjectLabel: String,
    val status: RunStatus = RunStatus.QUEUED,
    val trigger: RunTrigger,
    val requestedBy: Actor,
    val onBehalfOf: String? = null,
    val prompt: String = "",
    val output: String = "",
    val error: String = "",
    val createdAt: Ts,
    val startedAt: Ts? = null,
    val finishedAt: Ts? = null,
    val traceId: String = "",
    /** Policy `agents.patch_requires_approval` when the run started. A successful run then waits in AWAITING_APPROVAL. */
    val requiresApproval: Boolean = false,
    val approvedBy: Actor? = null,
    val approvedAt: Ts? = null,
    /** The alert that started an automatic run. */
    val alertId: String? = null,
    /** The approved runbook that an automatic run follows. */
    val runbookId: String? = null,
    val runbookTitle: String = "",
    /** When the run raised its alert to a person: it failed, or it left the runbook. */
    val raisedAt: Ts? = null,
    val version: Long = 1,
)
