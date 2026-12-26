package mayday.incidents.domain.model

/** A postmortem as a caller writes it. It replaces the text of the current one. */
data class PostmortemInput(
    /** Null keeps the current status. A new postmortem is a draft. */
    val status: PostmortemStatus? = null,
    val summary: String = "",
    val impact: String = "",
    val rootCause: String = "",
    val detection: String = "",
    val resolution: String = "",
    val lessons: String = "",
    val actionItems: List<ActionItemInput> = emptyList(),
)

data class ActionItemInput(
    val text: String,
    val owner: String = "",
    /** Null keeps the state of the current item with the same text and owner. A changed owner keeps it when no other item has that text. A new item is not done. */
    val done: Boolean? = null,
)
