package mayday.shared.infrastructure.credentials

import mayday.shared.infrastructure.credentials.GatewayAuth

/** Identity headers of the agent, for the AI gateway and the MCP servers that use the agent identity. */
fun interface GatewayIdentity {
    suspend fun gatewayAuth(): GatewayAuth
}
