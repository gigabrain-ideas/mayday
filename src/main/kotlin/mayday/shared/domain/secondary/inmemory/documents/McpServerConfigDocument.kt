package mayday.shared.domain.secondary.inmemory.documents

import kotlinx.serialization.Serializable
import mayday.agents.domain.model.McpServerConfig
import mayday.shared.infrastructure.json.Id
import mayday.shared.infrastructure.json.Ts

@Serializable
data class McpServerConfigDocument(
    val id: Id,
    val name: String,
    val url: String,
    val headerName: String = "Authorization",
    val credentialSealed: String = "",
    val toolAllowlist: List<String> = emptyList(),
    val enabled: Boolean = true,
    val createdAt: Ts,
    val useAgentIdentity: Boolean = false,
)

fun McpServerConfig.toDocument() =
    McpServerConfigDocument(
        id = id,
        name = name,
        url = url,
        headerName = headerName,
        credentialSealed = credentialSealed,
        toolAllowlist = toolAllowlist,
        enabled = enabled,
        createdAt = createdAt,
        useAgentIdentity = useAgentIdentity,
    )

fun McpServerConfigDocument.toDomain() =
    McpServerConfig(
        id = id,
        name = name,
        url = url,
        headerName = headerName,
        credentialSealed = credentialSealed,
        toolAllowlist = toolAllowlist,
        enabled = enabled,
        createdAt = createdAt,
        useAgentIdentity = useAgentIdentity,
    )
