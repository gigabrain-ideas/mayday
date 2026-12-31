package mayday.chat.domain.model

/** What Mayday says in the chat. [link] opens the alert or the incident; [path] is its path in the web interface. */
data class ChatAnswer(
    val text: String,
    val link: Link? = null,
) {
    data class Link(
        val label: String,
        val path: String,
    )
}
