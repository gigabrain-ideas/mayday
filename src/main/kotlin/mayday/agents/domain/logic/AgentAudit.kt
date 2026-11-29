package mayday.agents.domain.logic

import mayday.audit.domain.model.AuditActor
import mayday.audit.domain.model.AuditParty
import mayday.audit.domain.model.AuditTarget
import mayday.agents.domain.model.AgentConfig
import mayday.agents.domain.model.AgentRun

internal fun AgentConfig.target() = AuditTarget("agent", id, name)
internal fun AgentConfig.auditDetails() = mapOf(
    "kind" to kind.name, "role" to role.name, "enabled" to enabled.toString(), "delivery" to delivery.name,
    "actions" to actions.map { it.name }.sorted().joinToString(","), "endpoint" to endpointUrl.orEmpty(),
    "client" to clientId.orEmpty(),
)
internal fun AgentRun.target() = AuditTarget("agent_run", id, "$agentName: ${action.name}")
internal fun AgentRun.auditDetails() = buildMap {
    put("agent", agentId); put("action", action.name); put("trigger", trigger.name)
    put("subject", "${subjectKind.name.lowercase()}:$subjectId"); put("subjectLabel", subjectLabel)
    onBehalfOf?.let { put("onBehalfOf", it) }
    if (requiresApproval) put("requiresApproval", "true")
    approvedBy?.let { put("approvedBy", it.id) }
    runbookId?.let { put("runbook", it) }
}
internal fun AgentRun.agentActor() = AuditActor(AuditParty("agent", agentId, agentName), onBehalfOf?.let { AuditParty("user", it) }, runId = id)
