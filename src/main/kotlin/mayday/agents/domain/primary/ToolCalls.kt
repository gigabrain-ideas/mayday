package mayday.agents.domain.primary

import kotlinx.serialization.json.JsonObject
import mayday.agents.domain.model.ToolOutcome
import mayday.agents.domain.model.ToolSpec
import mayday.organization.domain.model.Principal

/** The tools of agents: external agents over MCP, and the built-in agent ([internal]). */
interface ToolCalls {
    /** The tools that the caller sees. */
    suspend fun tools(
        principal: Principal,
        internal: Boolean,
    ): List<ToolSpec>

    /** Calls a tool that the caller sees and records the call in the audit stream. Any other name is refused as unknown. */
    suspend fun call(
        principal: Principal,
        name: String,
        args: JsonObject,
        internal: Boolean,
    ): ToolOutcome

    /** Records a call that the runbook of the agent refused. [visible] is false when the agent does not see the tool. */
    suspend fun refused(
        principal: Principal,
        name: String,
        args: JsonObject,
        internal: Boolean,
        visible: Boolean,
    )
}
