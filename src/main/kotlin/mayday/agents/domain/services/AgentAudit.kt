package mayday.agents.domain.services

import mayday.agents.domain.model.Agent
import mayday.agents.domain.model.AgentRun
import mayday.audit.domain.model.AuditActor
import mayday.audit.domain.model.AuditParty
import mayday.audit.domain.model.AuditTarget

internal fun Agent.target() = AuditTarget("agent", id, name)

internal fun Agent.auditDetails() =
    mapOf(
        "kind" to kind.name,
        "role" to role.name,
        "enabled" to enabled.toString(),
        "delivery" to delivery.name,
        "actions" to actions.map { it.name }.sorted().joinToString(","),
        "endpoint" to endpointUrl.orEmpty(),
        "client" to clientId.orEmpty(),
    )

internal fun AgentRun.target() = AuditTarget("agent_run", id, "$agentName: ${action.name}")

internal fun AgentRun.auditDetails() =
    buildMap {
        put("agent", agentId.toString())
        put("action", action.name)
        put("trigger", trigger.name)
        put("subject", "${subjectKind.name.lowercase()}:$subjectId")
        put("subjectLabel", subjectLabel)
        onBehalfOf?.let { put("onBehalfOf", it.toString()) }
        if (requiresApproval) put("requiresApproval", "true")
        approvedBy?.let { put("approvedBy", it.ref) }
        runbookId?.let { put("runbook", it.toString()) }
    }

internal fun AgentRun.agentActor() =
    AuditActor(
        AuditParty("agent", agentId, agentName),
        onBehalfOf?.let {
            AuditParty("user", it)
        },
        runId = id,
    )
