package mayday.runbooks.domain.model


data class RunbookInput(
    /** Team ids or slugs, on create. */
    val teamIds: List<String> = emptyList(),
    val title: String,
    val body: String,
    val match: AlertMatch = AlertMatch(),
    val allowedTools: List<String> = emptyList(),
    /** The team (id or slug) that proposes the text. Empty: the first team of the caller among the runbook teams. */
    val proposingTeam: String = "",
)
