package mayday.agents.domain.model

/** [code] is the domain error code of a failed call, for example forbidden or locked. */
data class ToolOutcome(
    val content: String,
    val isError: Boolean = false,
    val code: String? = null,
)
