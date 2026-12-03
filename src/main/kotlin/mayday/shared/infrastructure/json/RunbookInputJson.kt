package mayday.shared.infrastructure.json

import kotlinx.serialization.Serializable
import mayday.runbooks.domain.model.RunbookInput

@Serializable
data class RunbookInputJson(
    val teamId: String = "",
    val title: String,
    val body: String,
    val match: AlertMatchJson = AlertMatchJson(),
    val allowedTools: List<String> = emptyList(),
)

fun RunbookInput.toJson() = RunbookInputJson(
    teamId = teamId, title = title, body = body, match = match.toJson(), allowedTools = allowedTools,
)

fun RunbookInputJson.toDomain() = RunbookInput(
    teamId = teamId, title = title, body = body, match = match.toDomain(), allowedTools = allowedTools,
)
