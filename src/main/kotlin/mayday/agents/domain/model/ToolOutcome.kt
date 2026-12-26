package mayday.agents.domain.model

/**
 * [code] is the domain error code of a failed call, for example forbidden or locked.
 * [visible] is false when the caller does not see a tool with the name that it called.
 */
data class ToolOutcome(
    val content: String,
    val isError: Boolean = false,
    val code: String? = null,
    val visible: Boolean = true,
)
