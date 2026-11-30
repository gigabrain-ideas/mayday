package mayday.agents.domain.model

/** The task that Mayday delivers to a push agent: the run, the subject, and the instructions and facts of the task. */
data class RunDispatch(
    val event: String,
    val run: AgentRun,
    val maydayUrl: String,
    val mcpUrl: String,
    val delegatedToken: String? = null,
    val subject: RunSubject,
    val instructions: String = "",
    val task: String = "",
)
