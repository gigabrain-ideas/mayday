package mayday.agents.domain.secondary.inmemory

import kotlinx.serialization.json.JsonObject
import mayday.Resettable
import mayday.agents.domain.model.ToolOutcome
import mayday.agents.domain.model.ToolSpec
import mayday.agents.domain.secondary.ToolCatalog
import mayday.organization.domain.model.Principal
import org.springframework.boot.test.context.TestComponent
import org.springframework.context.annotation.Fallback
import org.springframework.core.Ordered
import org.springframework.core.annotation.Order
import java.util.concurrent.CopyOnWriteArrayList

/** Tools that a test adds to the agent tools, after the Mayday tools and the remote MCP servers. */
@TestComponent
@Fallback
@Order(Ordered.LOWEST_PRECEDENCE)
class ExtraTools :
    ToolCatalog,
    Resettable {
    private val catalogs = CopyOnWriteArrayList<ToolCatalog>()

    fun add(catalog: ToolCatalog) = catalogs.add(catalog)

    override fun reset() = catalogs.clear()

    override suspend fun tools(
        principal: Principal,
        internal: Boolean,
    ): List<ToolSpec> = catalogs.flatMap { it.tools(principal, internal) }

    override suspend fun call(
        principal: Principal,
        name: String,
        args: JsonObject,
        internal: Boolean,
    ): ToolOutcome =
        catalogs.firstOrNull { c -> c.tools(principal, internal).any { it.name == name } }?.call(principal, name, args, internal)
            ?: ToolOutcome("Unknown tool '$name'", true, "not_found")
}
