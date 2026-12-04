package mayday.agents.domain.secondary

import kotlinx.serialization.json.JsonObject
import mayday.agents.domain.model.ToolOutcome
import mayday.agents.domain.model.ToolSpec
import mayday.organization.domain.model.Principal

/** Tools that an agent can call. [internal] is true for the built-in agent, which bypasses the MCP write switch. */
interface ToolCatalog {
    suspend fun tools(
        principal: Principal,
        internal: Boolean,
    ): List<ToolSpec>

    suspend fun call(
        principal: Principal,
        name: String,
        args: JsonObject,
        internal: Boolean,
    ): ToolOutcome
}
