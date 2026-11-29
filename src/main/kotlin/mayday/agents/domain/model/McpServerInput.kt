package mayday.agents.domain.model

import kotlinx.serialization.Serializable

@Serializable
data class McpServerInput(
    val name: String,
    val url: String,
    val headerName: String = "Authorization",
    val credential: String? = null,
    val toolAllowlist: List<String> = emptyList(),
    val enabled: Boolean = true,
    val useAgentIdentity: Boolean = false,
)
