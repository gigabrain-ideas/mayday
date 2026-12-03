package mayday.escalation.infrastructure.paging

import kotlinx.serialization.Serializable
import mayday.escalation.domain.model.PageRecipient

@Serializable
data class PageRecipientMessage(
    val id: String,
    val name: String,
    val email: String,
)

fun PageRecipient.toMessage() = PageRecipientMessage(id = id, name = name, email = email)
