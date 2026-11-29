package mayday.agents.domain.model

import kotlinx.serialization.Serializable
import mayday.shared.domain.model.Ts

@Serializable
data class McpServerConfig(
    val id: String,
    val name: String,
    val url: String,
    val headerName: String = "Authorization",
    val credentialSealed: String = "",
    val toolAllowlist: List<String> = emptyList(),
    val enabled: Boolean = true,
    val createdAt: Ts,
    /** Send the identity headers of the LLM settings (token and custom headers) instead of the static credential. */
    val useAgentIdentity: Boolean = false,
)
