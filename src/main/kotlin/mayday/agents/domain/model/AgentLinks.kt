package mayday.agents.domain.model

/** The addresses of Mayday that an agent gets with its task. */
data class AgentLinks(
    val mayday: String,
    val mcp: String,
    /** A runbook id follows it. */
    val runbooks: String,
)
