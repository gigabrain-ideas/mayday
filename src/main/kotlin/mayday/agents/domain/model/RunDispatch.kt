package mayday.agents.domain.model

/** A run that Mayday delivers to a push agent. */
data class RunDispatch(
    val event: String,
    val run: AgentRun,
    val maydayUrl: String,
    val mcpUrl: String,
    val delegatedToken: String? = null,
    val subject: RunSubject,
)
