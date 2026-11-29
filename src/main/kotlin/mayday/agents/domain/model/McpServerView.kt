package mayday.agents.domain.model

import kotlinx.serialization.Serializable

@Serializable
data class McpServerView(
    val id: String,
    val name: String,
    val url: String,
    val headerName: String,
    val hasCredential: Boolean,
    val toolAllowlist: List<String>,
    val enabled: Boolean,
    val useAgentIdentity: Boolean = false,
)
