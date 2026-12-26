package mayday.shared.infrastructure.json

import kotlinx.serialization.Serializable
import mayday.incidents.domain.model.ActionItem
import mayday.incidents.domain.model.ActionItemInput

@Serializable
data class ActionItemJson(
    val text: String,
    val owner: String = "",
    val done: Boolean = false,
)

fun ActionItem.toJson() = ActionItemJson(text = text, owner = owner, done = done)

fun ActionItemJson.toDomain() = ActionItemInput(text = text, owner = owner, done = done)
