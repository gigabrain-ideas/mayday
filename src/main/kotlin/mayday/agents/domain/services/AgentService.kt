package mayday.agents.domain.services

import mayday.agents.domain.model.Agent
import mayday.agents.domain.model.AgentAction
import mayday.agents.domain.model.AgentCredentials
import mayday.agents.domain.model.AgentInput
import mayday.agents.domain.model.AgentKind
import mayday.agents.domain.model.AgentTrigger
import mayday.agents.domain.model.Delivery
import mayday.agents.domain.model.INTERNAL_AGENT_ID
import mayday.agents.domain.primary.Agents
import mayday.agents.domain.secondary.AgentRepository
import mayday.audit.domain.model.AuditCategory
import mayday.audit.domain.primary.AuditTrail
import mayday.audit.domain.services.record
import mayday.organization.domain.model.OrgRole
import mayday.organization.domain.model.Principal
import mayday.organization.domain.services.Access
import mayday.organization.domain.services.CanRead
import mayday.organization.domain.services.IsAdmin
import mayday.organization.domain.services.audit
import mayday.organization.domain.services.caller
import mayday.shared.domain.model.Conflict
import mayday.shared.domain.model.DomainEvent
import mayday.shared.domain.model.Ids
import mayday.shared.domain.model.Invalid
import mayday.shared.domain.model.NotFound
import mayday.shared.domain.model.Severity
import mayday.shared.domain.secondary.EventPublisher
import mayday.shared.domain.services.SecretBox
import mayday.shared.domain.services.isHttpUrl
import org.springframework.stereotype.Service
import java.time.Clock
import java.util.UUID

@Service
class AgentService(
    private val agents: AgentRepository,
    private val llm: BudgetedLlm,
    private val executor: RunExecutor,
    private val box: SecretBox,
    private val events: EventPublisher,
    private val clock: Clock,
    private val audit: AuditTrail,
) : Agents {
    override suspend fun ensureInternalAgent() {
        if (agents.get(INTERNAL_AGENT_ID) != null) return
        val now = clock.instant()
        agents.save(
            Agent(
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

    @CanRead
    override suspend fun list(): List<Agent> = agents.list().sortedBy { it.name.lowercase() }.map(::redact)

    @CanRead
    override suspend fun get(id: UUID) = redact(agents.get(id) ?: throw NotFound("Agent"))

    @IsAdmin
    override suspend fun create(input: AgentInput): AgentCredentials {
        val by = caller()
        if (input.kind == AgentKind.INTERNAL) throw Invalid("The built-in agent exists already. Create external agents only.")
        validate(input, null)
        val now = clock.instant()
        val secret = Ids.secret(32)
        val agent =
            Agent(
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
                clientId = input.clientId?.trim()?.ifEmpty { null },
                createdAt = now,
                updatedAt = now,
            )
        agents.save(agent)
        audit.record(AuditCategory.AGENT, "agent.created", by.audit(), agent.target(), agent.auditDetails())
        events.publish(DomainEvent("agent.changed", agent.id, now))
        return AgentCredentials(redact(agent), secret)
    }

    @IsAdmin
    override suspend fun update(
        id: UUID,
        input: AgentInput,
    ): Agent {
        val by = caller()
        val cur = agents.get(id) ?: throw NotFound("Agent")
        val external = cur.kind == AgentKind.EXTERNAL
        if (external) validate(input, id)
        val next =
            cur.copy(
                name = input.name.trim().ifEmpty { cur.name },
                description = input.description,
                delivery = if (external) input.delivery else cur.delivery,
                endpointUrl = if (external) input.endpointUrl?.trim()?.ifEmpty { null } else null,
                actions = input.actions,
                triggers = input.triggers,
                role = input.role,
                enabled = input.enabled,
                instructions = input.instructions,
                clientId = if (external) input.clientId?.trim()?.ifEmpty { null } else null,
                updatedAt = clock.instant(),
            )
        agents.save(next)
        audit.record(
            AuditCategory.AGENT,
            "agent.updated",
            by.audit(),
            next.target(),
            next.auditDetails() +
                buildMap {
                    if (cur.role != next.role) put("role.from", cur.role.name)
                    if (cur.enabled != next.enabled) put("enabled.from", cur.enabled.toString())
                },
        )
        events.publish(DomainEvent("agent.changed", id, clock.instant()))
        if (cur.delivery == Delivery.PULL && next.delivery == Delivery.PUSH) executor.deliverQueued(id)
        return redact(next)
    }

    @IsAdmin
    override suspend fun rotateCredentials(id: UUID): AgentCredentials {
        val by = caller()
        val cur = agents.get(id) ?: throw NotFound("Agent")
        if (cur.kind != AgentKind.EXTERNAL) throw Invalid("The built-in agent has no credentials")
        val secret = Ids.secret(32)
        val next = cur.copy(secretSealed = box.seal(secret), updatedAt = clock.instant())
        agents.save(next)
        audit.record(AuditCategory.AGENT, "agent.credentials_rotated", by.audit(), next.target())
        return AgentCredentials(redact(next), secret)
    }

    @IsAdmin
    override suspend fun delete(id: UUID) {
        val by = caller()
        if (id == INTERNAL_AGENT_ID) throw Invalid("Disable the built-in agent instead of deleting it")
        val gone = agents.get(id) ?: throw NotFound("Agent")
        agents.delete(id)
        audit.record(AuditCategory.AGENT, "agent.deleted", by.audit(), gone.target())
        events.publish(DomainEvent("agent.changed", id, clock.instant()))
    }

    @CanRead
    override suspend fun eligible(action: AgentAction): List<Agent> =
        agents
            .list()
            .filter { it.enabled && action in it.actions && (it.kind == AgentKind.EXTERNAL || internalReady()) }
            .sortedBy { if (it.kind == AgentKind.INTERNAL) 0 else 1 }
            .map(::redact)

    override suspend fun internalReady(): Boolean = llm.unavailable() == null && agents.get(INTERNAL_AGENT_ID)?.enabled == true

    private fun redact(a: Agent) = a.copy(secretSealed = if (a.secretSealed.isEmpty()) "" else "set")

    private suspend fun validate(
        input: AgentInput,
        id: UUID?,
    ) {
        if (input.name.isBlank()) throw Invalid("Name is required")
        if (input.actions.isEmpty()) throw Invalid("Select at least one action")
        if (input.delivery == Delivery.PUSH &&
            !isHttpUrl(input.endpointUrl?.trim().orEmpty())
        ) {
            throw Invalid("A push agent needs an http(s) endpoint URL")
        }
        input.triggers.forEach {
            if (it.action !in
                input.actions
            ) {
                throw Invalid("Trigger action ${it.action} is not enabled for this agent")
            }
        }
        val client = input.clientId?.trim()?.ifEmpty { null }
        if (input.delivery == Delivery.PULL && client == null) throw Invalid("A pull agent needs the client ID of its identity")
        if (client != null &&
            agents.byClientId(client)?.takeIf { it.id != id } != null
        ) {
            throw Conflict("Another agent uses the client $client")
        }
    }
}
