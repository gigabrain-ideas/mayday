package mayday.runbooks.domain.model

import java.util.UUID

data class RunbookInput(
    /** Team ids, on create. */
    val teamIds: List<UUID> = emptyList(),
    val title: String,
    val body: String,
    val match: AlertMatch = AlertMatch(),
    val allowedTools: List<String> = emptyList(),
    /** The team that proposes the text. Empty: the first team of the caller among the runbook teams. */
    val proposingTeam: UUID? = null,
)
