package mayday.agents.domain.model

/** The task that a pull agent claims: the run, the subject, and the instructions and facts of the task. */
data class ClaimedRun(
    val run: AgentRun,
    val delegatedToken: String? = null,
    val subject: RunSubject,
    val instructions: String = "",
    val task: String = "",
)
