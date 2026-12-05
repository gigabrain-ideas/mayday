package mayday.oncall.infrastructure.paging

import kotlinx.serialization.Serializable
import mayday.oncall.domain.model.PageRecipient
import mayday.shared.infrastructure.json.Id

@Serializable
data class PageRecipientMessage(
    val id: Id,
    val name: String,
    val email: String,
)

fun PageRecipient.toMessage() = PageRecipientMessage(id = id, name = name, email = email)
