package mayday.agents.infrastructure.tools

import kotlinx.serialization.json.JsonObject
import mayday.agents.domain.model.ToolOutcome
import mayday.agents.domain.model.ToolSpec
import mayday.agents.domain.secondary.ToolCatalog
import mayday.agents.domain.services.AuditedTools
import mayday.audit.domain.primary.AuditTrail
import mayday.organization.domain.model.Principal
import org.springframework.stereotype.Service

/**
 * The tools of the agents: every other [ToolCatalog] bean in its order, audited. A tool name goes to the first catalog that has it.
 * The other catalogs are fallback beans, so a single [ToolCatalog] injection gets this one.
 */
@Service
class AgentTools(
    parts: List<ToolCatalog>,
    audit: AuditTrail,
) : ToolCatalog by AuditedTools(Combined(parts), audit) {
    private class Combined(
        private val parts: List<ToolCatalog>,
    ) : ToolCatalog {
        override suspend fun tools(
            principal: Principal,
            internal: Boolean,
        ): List<ToolSpec> = parts.flatMap { it.tools(principal, internal) }.distinctBy { it.name }

        override suspend fun call(
            principal: Principal,
            name: String,
            args: JsonObject,
            internal: Boolean,
        ): ToolOutcome =
            parts.firstOrNull { p -> p.tools(principal, internal).any { it.name == name } }?.call(principal, name, args, internal)
                ?: ToolOutcome("Unknown tool '$name'", true, "not_found")
    }
}
