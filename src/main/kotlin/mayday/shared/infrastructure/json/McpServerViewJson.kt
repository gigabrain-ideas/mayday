package mayday.shared.infrastructure.json

import kotlinx.serialization.Serializable
import mayday.agents.domain.model.McpServerView

@Serializable
data class McpServerViewJson(
    val id: String,
    val name: String,
    val url: String,
    val headerName: String,
    val hasCredential: Boolean,
    val toolAllowlist: List<String>,
    val enabled: Boolean,
    val useAgentIdentity: Boolean = false,
)

fun McpServerView.toJson() =
    McpServerViewJson(
        id = id,
        name = name,
        url = url,
        headerName = headerName,
        hasCredential = hasCredential,
        toolAllowlist = toolAllowlist,
        enabled = enabled,
        useAgentIdentity = useAgentIdentity,
    )
