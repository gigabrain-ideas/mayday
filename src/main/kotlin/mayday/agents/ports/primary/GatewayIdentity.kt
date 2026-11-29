package mayday.agents.ports.primary

import mayday.agents.domain.model.GatewayAuth

/** Identity headers of the agent, for the AI gateway and the MCP servers that use the agent identity. */
fun interface GatewayIdentity {
    suspend fun gatewayAuth(): GatewayAuth
}
