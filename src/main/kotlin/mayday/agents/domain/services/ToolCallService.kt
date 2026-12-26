package mayday.agents.domain.services

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import mayday.agents.domain.model.ToolAccess
import mayday.agents.domain.model.ToolOutcome
import mayday.agents.domain.model.ToolSpec
import mayday.agents.domain.primary.ToolCalls
import mayday.agents.domain.primary.ToolPolicy
import mayday.agents.domain.secondary.ToolCatalog
import mayday.audit.domain.model.AuditCategory
import mayday.audit.domain.model.AuditEntry
import mayday.audit.domain.model.AuditOutcome
import mayday.audit.domain.model.AuditSource
import mayday.audit.domain.model.auditContext
import mayday.audit.domain.primary.AuditTrail
import mayday.organization.domain.model.Principal
import mayday.organization.domain.services.audit
import org.springframework.stereotype.Service

/**
 * The tools of every [ToolCatalog] in its order. [ToolPolicy] decides which of them a caller sees. A tool name goes to the first catalog
 * that shows it to the caller. Each call is recorded with the actor, the person the agent acts for, the run and the result.
 */
@Service
class ToolCallService(
    private val catalogs: List<ToolCatalog>,
    private val policy: ToolPolicy,
    private val audit: AuditTrail,
) : ToolCalls {
    override suspend fun tools(
        principal: Principal,
        internal: Boolean,
    ): List<ToolSpec> = catalogs.flatMap { visible(it, principal, internal) }.distinctBy { it.name }

    private suspend fun visible(
        catalog: ToolCatalog,
        principal: Principal,
        internal: Boolean,
    ) = catalog.tools(principal, internal).filter { policy.allows(principal, it, internal) }

    override suspend fun call(
        principal: Principal,
        name: String,
        args: JsonObject,
        internal: Boolean,
    ): ToolOutcome {
        for (catalog in catalogs) {
            val tool = visible(catalog, principal, internal).firstOrNull { it.name == name } ?: continue
            val out =
                try {
                    catalog.call(principal, name, args, internal)
                } catch (e: Exception) {
                    record(principal, name, args, internal, tool, AuditOutcome.FAILURE, "error")
                    throw e
                }
            val error = if (out.isError) out.code ?: "tool_error" else null
            record(principal, name, args, internal, tool, AuditOutcome.of(error), error)
            return out
        }
        refused(principal, name, args, internal, visible = false)
        return ToolOutcome("Unknown tool '$name'", true, "not_found", visible = false)
    }

    override suspend fun refused(
        principal: Principal,
        name: String,
        args: JsonObject,
        internal: Boolean,
        visible: Boolean,
    ) {
        val tool = if (visible) tools(principal, internal).firstOrNull { it.name == name } else null
        record(principal, name, args, internal, tool, AuditOutcome.DENIED, if (tool == null) "not_allowed" else "forbidden")
    }

    /** [tool] is null when the caller does not see a tool with this name. */
    private suspend fun record(
        principal: Principal,
        name: String,
        args: JsonObject,
        internal: Boolean,
        tool: ToolSpec?,
        outcome: AuditOutcome,
        reason: String?,
    ) {
        val ctx = auditContext()
        val read = tool?.access == ToolAccess.READ
        val access = (tool ?: catalogs.firstNotNullOfOrNull { c -> c.tools(principal, internal).firstOrNull { it.name == name } })?.access
        val identifiers = if (access == null || access == ToolAccess.REMOTE) emptyMap() else arguments(args)
        audit.emit(
            AuditEntry(
                AuditCategory.AUTHORIZATION,
                "tool:$name",
                principal.audit(ctx?.caller?.credential),
                outcome,
                details = mapOf("tool" to name, if (tool == null) "visible" to "false" else "write" to "${!read}") + identifiers,
                reason = reason,
                source = if (internal) AuditSource("internal-agent") else ctx?.source ?: AuditSource("mcp"),
                read = read,
            ),
        )
    }

    private companion object {
        val RECORDED =
            setOf(
                "id",
                "ref",
                "team",
                "teams",
                "scope",
                "key",
                "role",
                "severity",
                "status",
                "enforcement",
                "state",
                "fingerprint",
                "owner",
            )

        /** Only identifiers and enumerated values of the arguments of a Mayday tool go to the stream, never free text. */
        fun arguments(args: JsonObject): Map<String, String> =
            args.entries
                .asSequence()
                .filter { (k, _) -> k in RECORDED || k.endsWith("_id") }
                .mapNotNull { (k, v) ->
                    val text =
                        when (v) {
                            is JsonPrimitive -> v.content
                            is JsonArray -> v.mapNotNull { (it as? JsonPrimitive)?.content }.joinToString(",")
                            else -> null
                        } ?: return@mapNotNull null
                    "arg.$k" to text.take(200)
                }.take(12)
                .toMap()
    }
}
