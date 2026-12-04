package mayday.shared.infrastructure.json

import kotlinx.serialization.Serializable
import mayday.agents.domain.model.McpServerInput

@Serializable
data class McpServerInputJson(
    val name: String,
    val url: String,
    val headerName: String = "Authorization",
    val credential: String? = null,
    val toolAllowlist: List<String> = emptyList(),
    val enabled: Boolean = true,
    val useAgentIdentity: Boolean = false,
)

fun McpServerInput.toJson() =
    McpServerInputJson(
        name = name,
        url = url,
        headerName = headerName,
        credential = credential,
        toolAllowlist = toolAllowlist,
        enabled = enabled,
        useAgentIdentity = useAgentIdentity,
    )

fun McpServerInputJson.toDomain() =
    McpServerInput(
        name = name,
        url = url,
        headerName = headerName,
        credential = credential,
        toolAllowlist = toolAllowlist,
        enabled = enabled,
        useAgentIdentity = useAgentIdentity,
    )
