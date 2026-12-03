package mayday.shared.domain.secondary.inmemory.documents

import kotlinx.serialization.Serializable
import mayday.incidents.domain.model.ActionItem

@Serializable
data class ActionItemDocument(
    val text: String,
    val owner: String = "",
    val done: Boolean = false,
)

fun ActionItem.toDocument() = ActionItemDocument(text = text, owner = owner, done = done)

fun ActionItemDocument.toDomain() = ActionItem(text = text, owner = owner, done = done)
