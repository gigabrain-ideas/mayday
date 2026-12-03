package mayday.connections.domain.services

import mayday.shared.domain.services.isHttpUrl

import mayday.connections.domain.model.McpServerConfig
import mayday.connections.domain.model.McpServerInput
import mayday.connections.domain.model.McpServerView
import mayday.connections.domain.primary.McpServers
import mayday.connections.domain.secondary.McpServerRepository
import mayday.audit.domain.services.record
import mayday.audit.domain.model.AuditCategory
import mayday.audit.domain.model.AuditTarget
import mayday.audit.domain.primary.AuditTrail
import mayday.identity.domain.services.Access
import mayday.identity.domain.services.audit
import mayday.identity.domain.model.Principal
import mayday.shared.domain.services.SecretBox
import mayday.shared.domain.model.DomainEvent
import mayday.shared.domain.model.Ids
import mayday.shared.domain.model.Invalid
import mayday.shared.domain.model.NotFound
import mayday.shared.domain.secondary.EventPublisher
import org.springframework.stereotype.Service
import java.time.Clock

@Service
class McpServerService(
    private val servers: McpServerRepository,
    private val box: SecretBox,
    private val events: EventPublisher,
    private val clock: Clock,
    private val audit: AuditTrail,
) : McpServers {
    override suspend fun mcpServers(by: Principal): List<McpServerView> {
        Access.requireRead(by)
        return servers.list().sortedBy { it.name.lowercase() }.map(::view)
    }

    override suspend fun saveMcpServer(by: Principal, id: String?, input: McpServerInput): McpServerView {
        Access.requireAdmin(by)
        if (!isHttpUrl(input.url.trim(), needsHost = false)) throw Invalid("The MCP server URL must use http or https")
        if (input.name.isBlank()) throw Invalid("Name is required")
        val cur = id?.let { servers.get(it) ?: throw NotFound("MCP server") }
        val s = McpServerConfig(
            id = cur?.id ?: Ids.new(),
            name = input.name.trim(),
            url = input.url.trim(),
            headerName = input.headerName.ifBlank { "Authorization" },
            credentialSealed = when {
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
        audit.record(AuditCategory.CONFIGURATION, if (cur == null) "mcp_server.created" else "mcp_server.updated", by.audit(),
            AuditTarget("mcp_server", s.id, s.name), mapOf(
                "url" to s.url, "enabled" to s.enabled.toString(), "useAgentIdentity" to s.useAgentIdentity.toString(),
                "toolAllowlist" to s.toolAllowlist.joinToString(","), "credentialChanged" to (input.credential != null).toString(),
            ))
        events.publish(DomainEvent("mcp_server.changed", s.id, clock.instant()))
        return view(s)
    }

    override suspend fun deleteMcpServer(by: Principal, id: String) {
        Access.requireAdmin(by)
        servers.delete(id)
        audit.record(AuditCategory.CONFIGURATION, "mcp_server.deleted", by.audit(), AuditTarget("mcp_server", id))
        events.publish(DomainEvent("mcp_server.changed", id, clock.instant()))
    }

    private fun view(s: McpServerConfig) =
        McpServerView(s.id, s.name, s.url, s.headerName, s.credentialSealed.isNotEmpty(), s.toolAllowlist, s.enabled, s.useAgentIdentity)
}
