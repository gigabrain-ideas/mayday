package mayday.agents.domain.logic

import mayday.agents.domain.model.AgentAction
import mayday.agents.domain.model.AgentConfig
import mayday.agents.domain.model.AgentCredentials
import mayday.agents.domain.model.AgentInput
import mayday.agents.domain.model.AgentKind
import mayday.agents.domain.model.AgentTrigger
import mayday.agents.domain.model.Delivery
import mayday.agents.domain.model.INTERNAL_AGENT_ID
import mayday.agents.ports.primary.Agents
import mayday.agents.ports.secondary.AgentRepository
import mayday.audit.domain.logic.record
import mayday.audit.domain.model.AuditCategory
import mayday.audit.ports.primary.AuditTrail
import mayday.identity.domain.logic.Access
import mayday.identity.domain.logic.audit
import mayday.identity.domain.model.OrgRole
import mayday.identity.domain.model.Principal
import mayday.identity.ports.primary.Identity
import mayday.shared.domain.logic.SecretBox
import mayday.shared.domain.model.DomainEvent
import mayday.shared.domain.model.Ids
import mayday.shared.domain.model.Invalid
import mayday.shared.domain.model.NotFound
import mayday.shared.domain.model.Severity
import mayday.shared.ports.secondary.EventPublisher
import org.springframework.context.annotation.Lazy
import org.springframework.stereotype.Service
import java.time.Clock

@Service
class AgentConfigService(
    private val agents: AgentRepository,
    @Lazy private val identity: Identity,
    private val llm: LlmSettingsService,
    private val box: SecretBox,
    private val events: EventPublisher,
    private val clock: Clock,
    private val audit: AuditTrail,
) : Agents {
    override suspend fun ensureInternalAgent() {
        if (agents.get(INTERNAL_AGENT_ID) != null) return
        val now = clock.instant()
        agents.save(
            AgentConfig(
                id = INTERNAL_AGENT_ID,
                name = "Mayday agent",
                description = "Built-in agent. It uses the configured LLM provider and the tool gateway.",
                kind = AgentKind.INTERNAL,
                actions = AgentAction.entries.toSet(),
                triggers = listOf(AgentTrigger(minSeverity = Severity.SEV2, action = AgentAction.ANALYZE)),
                role = OrgRole.MEMBER,
                createdAt = now,
                updatedAt = now,
            ),
        )
    }

    override suspend fun list(by: Principal): List<AgentConfig> = Access.requireRead(by).let { agents.list().sortedBy { it.name.lowercase() }.map(::redact) }

    override suspend fun get(by: Principal, id: String) = Access.requireRead(by).let { redact(agents.get(id) ?: throw NotFound("Agent")) }

    override suspend fun create(by: Principal, input: AgentInput): AgentCredentials {
        Access.requireAdmin(by)
        if (input.kind == AgentKind.INTERNAL) throw Invalid("The built-in agent exists already. Create external agents only.")
        validate(input)
        val now = clock.instant()
        val secret = Ids.secret(32)
        val agent = AgentConfig(
            id = Ids.new(),
            name = input.name.trim(),
            description = input.description,
            kind = AgentKind.EXTERNAL,
            delivery = input.delivery,
            endpointUrl = input.endpointUrl?.trim()?.ifEmpty { null },
            secretSealed = box.seal(secret),
            actions = input.actions,
            triggers = input.triggers,
            role = input.role,
            enabled = input.enabled,
            instructions = input.instructions,
            createdAt = now,
            updatedAt = now,
        )
        agents.save(agent)
        audit.record(AuditCategory.AGENT, "agent.created", by.audit(), agent.target(), agent.auditDetails())
        val token = identity.issueAgentToken(agent.id, "${agent.name} identity", agent.role.agentScopes(), by.audit())
        events.publish(DomainEvent("agent.changed", agent.id, now))
        return AgentCredentials(redact(agent), token, secret)
    }

    override suspend fun update(by: Principal, id: String, input: AgentInput): AgentConfig {
        Access.requireAdmin(by)
        val cur = agents.get(id) ?: throw NotFound("Agent")
        val external = cur.kind == AgentKind.EXTERNAL
        if (external) validate(input)
        val next = cur.copy(
            name = input.name.trim().ifEmpty { cur.name },
            description = input.description,
            delivery = if (external) input.delivery else cur.delivery,
            endpointUrl = if (external) input.endpointUrl?.trim()?.ifEmpty { null } else null,
            actions = input.actions,
            triggers = input.triggers,
            role = input.role,
            enabled = input.enabled,
            instructions = input.instructions,
            updatedAt = clock.instant(),
        )
        agents.save(next)
        audit.record(AuditCategory.AGENT, "agent.updated", by.audit(), next.target(), next.auditDetails() + buildMap {
            if (cur.role != next.role) put("role.from", cur.role.name)
            if (cur.enabled != next.enabled) put("enabled.from", cur.enabled.toString())
        })
        if (cur.role != next.role && external) identity.revokeAgentTokens(id, by.audit())
        events.publish(DomainEvent("agent.changed", id, clock.instant()))
        return redact(next)
    }

    override suspend fun rotateCredentials(by: Principal, id: String): AgentCredentials {
        Access.requireAdmin(by)
        val cur = agents.get(id) ?: throw NotFound("Agent")
        if (cur.kind != AgentKind.EXTERNAL) throw Invalid("The built-in agent has no credentials")
        identity.revokeAgentTokens(id, by.audit())
        val secret = Ids.secret(32)
        val next = cur.copy(secretSealed = box.seal(secret), updatedAt = clock.instant())
        agents.save(next)
        audit.record(AuditCategory.AGENT, "agent.credentials_rotated", by.audit(), next.target())
        val token = identity.issueAgentToken(id, "${cur.name} identity", cur.role.agentScopes(), by.audit())
        return AgentCredentials(redact(next), token, secret)
    }

    override suspend fun delete(by: Principal, id: String) {
        Access.requireAdmin(by)
        if (id == INTERNAL_AGENT_ID) throw Invalid("Disable the built-in agent instead of deleting it")
        val gone = agents.get(id) ?: throw NotFound("Agent")
        identity.revokeAgentTokens(id, by.audit())
        agents.delete(id)
        audit.record(AuditCategory.AGENT, "agent.deleted", by.audit(), gone.target())
        events.publish(DomainEvent("agent.changed", id, clock.instant()))
    }

    override suspend fun eligible(action: AgentAction): List<AgentConfig> = agents.list()
        .filter { it.enabled && action in it.actions && (it.kind == AgentKind.EXTERNAL || internalReady()) }
        .sortedBy { if (it.kind == AgentKind.INTERNAL) 0 else 1 }
        .map(::redact)

    override suspend fun internalReady(): Boolean = llm.ready() && agents.get(INTERNAL_AGENT_ID)?.enabled == true

    private fun redact(a: AgentConfig) = a.copy(secretSealed = if (a.secretSealed.isEmpty()) "" else "set")

    private fun validate(input: AgentInput) {
        if (input.name.isBlank()) throw Invalid("Name is required")
        if (input.actions.isEmpty()) throw Invalid("Select at least one action")
        if (input.delivery == Delivery.PUSH && !isHttpUrl(input.endpointUrl?.trim().orEmpty())) throw Invalid("A push agent needs an http(s) endpoint URL")
        input.triggers.forEach { if (it.action !in input.actions) throw Invalid("Trigger action ${it.action} is not enabled for this agent") }
    }
}
