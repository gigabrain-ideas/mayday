package mayday.incidents.domain.model

data class ActionItem(
    val text: String,
    val owner: String = "",
    val done: Boolean = false,
)
