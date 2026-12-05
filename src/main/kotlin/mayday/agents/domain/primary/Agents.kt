package mayday.agents.domain.primary

import mayday.agents.domain.model.Agent
import mayday.agents.domain.model.AgentAction
import mayday.agents.domain.model.AgentCredentials
import mayday.agents.domain.model.AgentInput
import mayday.organization.domain.model.Principal
import java.util.UUID

/** The agents of the organization: the built-in agent and the external agents. Secrets are redacted in every answer. */
interface Agents {
    suspend fun list(): List<Agent>

    suspend fun get(id: UUID): Agent

    /** Creates an external agent. The answer holds its token and signing secret, once. */
    suspend fun create(input: AgentInput): AgentCredentials

    /** A role change revokes the tokens of an external agent. */
    suspend fun update(
        id: UUID,
        input: AgentInput,
    ): Agent

    suspend fun rotateCredentials(id: UUID): AgentCredentials

    suspend fun delete(id: UUID)

    /** Agents that can perform [action] right now, the built-in agent first. */
    suspend fun eligible(action: AgentAction): List<Agent>

    /** True when the LLM provider takes calls and the built-in agent is enabled. */
    suspend fun internalReady(): Boolean

    /** Creates the built-in agent when it does not exist. */
    suspend fun ensureInternalAgent()
}
