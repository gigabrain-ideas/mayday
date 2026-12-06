package mayday.agents.domain.model

import java.time.Instant
import java.util.UUID

data class McpServerConfig(
    val id: UUID,
    val name: String,
    val url: String,
    val headerName: String = "Authorization",
    val credentialSealed: String = "",
    val toolAllowlist: List<String> = emptyList(),
    val enabled: Boolean = true,
    val createdAt: Instant,
    /** Send the identity headers of the LLM settings (token and custom headers) instead of the static credential. */
    val useAgentIdentity: Boolean = false,
)
