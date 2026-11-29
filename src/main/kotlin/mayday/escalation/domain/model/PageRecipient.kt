package mayday.escalation.domain.model

import kotlinx.serialization.Serializable

@Serializable
data class PageRecipient(val id: String, val name: String, val email: String)
