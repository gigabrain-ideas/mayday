package mayday.incidents.domain.model

import kotlinx.serialization.Serializable

@Serializable
data class ActionItem(val text: String, val owner: String = "", val done: Boolean = false)
