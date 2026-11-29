package mayday.agents.ports.primary

import mayday.agents.domain.model.AgentAction
import mayday.agents.domain.model.AgentConfig
import mayday.agents.domain.model.AgentCredentials
import mayday.agents.domain.model.AgentInput
import mayday.identity.domain.model.Principal

/** The agents of the organization: the built-in agent and the external agents. Secrets are redacted in every answer. */
interface Agents {
    suspend fun list(by: Principal): List<AgentConfig>

    suspend fun get(by: Principal, id: String): AgentConfig

    /** Creates an external agent. The answer holds its token and signing secret, once. */
    suspend fun create(by: Principal, input: AgentInput): AgentCredentials

    /** A role change revokes the tokens of an external agent. */
    suspend fun update(by: Principal, id: String, input: AgentInput): AgentConfig

    suspend fun rotateCredentials(by: Principal, id: String): AgentCredentials

    suspend fun delete(by: Principal, id: String)

    /** Agents that can perform [action] right now, the built-in agent first. */
    suspend fun eligible(action: AgentAction): List<AgentConfig>

    /** True when the LLM settings are complete and the built-in agent is enabled. */
    suspend fun internalReady(): Boolean

    /** Creates the built-in agent when it does not exist. */
    suspend fun ensureInternalAgent()
}
