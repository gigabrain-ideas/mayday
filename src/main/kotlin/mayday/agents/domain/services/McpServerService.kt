package mayday.agents.domain.services

import mayday.agents.domain.model.McpServerConfig
import mayday.agents.domain.model.McpServerInput
import mayday.agents.domain.model.McpServerView
import mayday.agents.domain.model.ToolAccess
import mayday.agents.domain.primary.McpConnections
import mayday.agents.domain.primary.McpServers
import mayday.agents.domain.secondary.McpServerRepository
import mayday.audit.domain.model.AuditCategory
import mayday.audit.domain.model.AuditTarget
import mayday.audit.domain.primary.AuditTrail
import mayday.audit.domain.services.record
import mayday.organization.domain.model.Principal
import mayday.organization.domain.services.Access
import mayday.organization.domain.services.CanRead
import mayday.organization.domain.services.IsAdmin
import mayday.organization.domain.services.audit
import mayday.organization.domain.services.caller
import mayday.shared.domain.model.DomainEvent
import mayday.shared.domain.model.Ids
import mayday.shared.domain.model.Invalid
import mayday.shared.domain.model.NotFound
import mayday.shared.domain.secondary.EventPublisher
import mayday.shared.domain.services.SecretBox
import mayday.shared.domain.services.isHttpUrl
import org.springframework.stereotype.Service
import java.time.Clock
import java.util.UUID

@Service
class McpServerService(
    private val servers: McpServerRepository,
    private val box: SecretBox,
    private val events: EventPublisher,
    private val clock: Clock,
    private val audit: AuditTrail,
) : McpServers,
    McpConnections {
    override suspend fun connections(internal: Boolean): List<McpServerConfig> =
        if (ToolAccess.REMOTE.offeredTo(internal)) servers.list().filter { it.enabled } else emptyList()

    override fun credential(server: McpServerConfig): String = box.open(server.credentialSealed)

    @CanRead
    override suspend fun mcpServers(): List<McpServerView> = servers.list().sortedBy { it.name.lowercase() }.map(::view)

    @IsAdmin
    override suspend fun saveMcpServer(
        id: UUID?,
        input: McpServerInput,
    ): McpServerView {
        val by = caller()
        if (!isHttpUrl(input.url.trim(), needsHost = false)) throw Invalid("The MCP server URL must use http or https")
        if (input.name.isBlank()) throw Invalid("Name is required")
        val cur = id?.let { servers.get(it) ?: throw NotFound("MCP server") }
        val s =
            McpServerConfig(
                id = cur?.id ?: Ids.new(),
                name = input.name.trim(),
                url = input.url.trim(),
                headerName = input.headerName.ifBlank { "Authorization" },
                credentialSealed =
                    when {
                        input.credential == null -> cur?.credentialSealed.orEmpty()
                        input.credential.isBlank() -> ""
                        else -> box.seal(input.credential)
                    },
                toolAllowlist = input.toolAllowlist.map { it.trim() }.filter { it.isNotEmpty() },
                enabled = input.enabled,
                createdAt = cur?.createdAt ?: clock.instant(),
                useAgentIdentity = input.useAgentIdentity,
            )
        servers.save(s)
        audit.record(
            AuditCategory.CONFIGURATION,
            if (cur == null) "mcp_server.created" else "mcp_server.updated",
            by.audit(),
            AuditTarget("mcp_server", s.id, s.name),
            mapOf(
                "url" to s.url,
                "enabled" to s.enabled.toString(),
                "useAgentIdentity" to s.useAgentIdentity.toString(),
                "toolAllowlist" to s.toolAllowlist.joinToString(","),
                "credentialChanged" to (input.credential != null).toString(),
            ),
        )
        events.publish(DomainEvent("mcp_server.changed", s.id, clock.instant()))
        return view(s)
    }

    @IsAdmin
    override suspend fun deleteMcpServer(id: UUID) {
        val by = caller()
        servers.delete(id)
        audit.record(AuditCategory.CONFIGURATION, "mcp_server.deleted", by.audit(), AuditTarget("mcp_server", id))
        events.publish(DomainEvent("mcp_server.changed", id, clock.instant()))
    }

    private fun view(s: McpServerConfig) =
        McpServerView(s.id, s.name, s.url, s.headerName, s.credentialSealed.isNotEmpty(), s.toolAllowlist, s.enabled, s.useAgentIdentity)
}
