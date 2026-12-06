package mayday.agents.domain.model

import java.util.UUID

data class McpServerView(
    val id: UUID,
    val name: String,
    val url: String,
    val headerName: String,
    val hasCredential: Boolean,
    val toolAllowlist: List<String>,
    val enabled: Boolean,
    val useAgentIdentity: Boolean = false,
)
