package mayday.shared.infrastructure.credentials

import mayday.connections.domain.model.AuthStyle

import mayday.shared.infrastructure.credentials.CredentialProvider

/**
 * Identity headers of the agent for the AI gateway and the tools gateway: the credential in the [style] header and
 * the custom [headers] (for example an agent registry id such as `x-company-agent-id`).
 */
class GatewayAuth(
    val style: AuthStyle,
    val credential: CredentialProvider?,
    val headers: Map<String, String> = emptyMap(),
) {
    suspend fun headers(): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        headers.forEach { (k, v) -> if (k.isNotBlank()) out[k.trim()] = v }
        val token = credential?.token()
        if (!token.isNullOrEmpty()) {
            when (style) {
                AuthStyle.API_KEY -> out["x-api-key"] = token
                AuthStyle.BEARER -> out["Authorization"] = "Bearer $token"
            }
        }
        return out
    }

    fun invalidate() = credential?.invalidate() ?: Unit
}
