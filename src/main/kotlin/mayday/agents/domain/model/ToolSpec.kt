package mayday.agents.domain.model

import kotlinx.serialization.json.JsonObject

data class ToolSpec(
    val name: String,
    val description: String,
    val inputSchema: JsonObject,
    val access: ToolAccess,
    val admin: Boolean = false,
    /** Only external agents use it, for their own runs. */
    val agentOnly: Boolean = false,
    /** It declares a new incident. */
    val opensIncident: Boolean = false,
) {
    /** A read tool of Mayday that is not for administrators only. An agent that follows a runbook can always call it. */
    val readsMayday: Boolean get() = access == ToolAccess.READ && !admin
}
