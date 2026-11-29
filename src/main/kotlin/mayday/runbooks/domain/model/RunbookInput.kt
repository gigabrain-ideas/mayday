package mayday.runbooks.domain.model


data class RunbookInput(
    val teamId: String = "",
    val title: String,
    val body: String,
    val match: AlertMatch = AlertMatch(),
    val allowedTools: List<String> = emptyList(),
)
