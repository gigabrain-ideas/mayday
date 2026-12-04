package mayday.agents.domain.model

import mayday.shared.domain.model.Actor
import java.time.Instant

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
    val createdAt: Instant,
    val startedAt: Instant? = null,
    val finishedAt: Instant? = null,
    val traceId: String = "",
    /** Policy `agents.patch_requires_approval` when the run started. A successful run then waits in AWAITING_APPROVAL. */
    val requiresApproval: Boolean = false,
    val approvedBy: Actor? = null,
    val approvedAt: Instant? = null,
    /** The alert that started an automatic run. */
    val alertId: String? = null,
    /** The approved runbook that an automatic run follows. */
    val runbookId: String? = null,
    val runbookTitle: String = "",
    /** When the run raised its alert to a person: it failed, or it left the runbook. */
    val raisedAt: Instant? = null,
    /** The delegation of a manual run of an external agent. Its token works only while the run is not finished. */
    val delegationId: String? = null,
    val delegatedTokenSealed: String = "",
    val version: Long = 1,
)
