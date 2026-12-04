package mayday.shared.infrastructure.json

import kotlinx.serialization.Serializable
import mayday.runbooks.domain.model.RunbookInput

@Serializable
data class RunbookInputJson(
    val teamIds: List<String> = emptyList(),
    val title: String,
    val body: String,
    val match: AlertMatchJson = AlertMatchJson(),
    val allowedTools: List<String> = emptyList(),
)

fun RunbookInput.toJson() = RunbookInputJson(
    teamIds = teamIds, title = title, body = body, match = match.toJson(), allowedTools = allowedTools,
)

fun RunbookInputJson.toDomain() = RunbookInput(
    teamIds = teamIds, title = title, body = body, match = match.toDomain(), allowedTools = allowedTools,
)
