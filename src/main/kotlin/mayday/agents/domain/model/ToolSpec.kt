package mayday.agents.domain.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

@Serializable
data class ToolSpec(
    val name: String,
    val description: String,
    val inputSchema: JsonObject,
    val write: Boolean = false,
    val admin: Boolean = false,
)
