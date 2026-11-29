package mayday.agents.domain.model

import kotlinx.serialization.json.JsonObject

data class ToolSpec(
    val name: String,
    val description: String,
    val inputSchema: JsonObject,
    val write: Boolean = false,
    val admin: Boolean = false,
    /** Only external agents use it, for their own runs. */
    val agentOnly: Boolean = false,
    /** It declares a new incident. */
    val opensIncident: Boolean = false,
)
