package mayday.oncall.domain.model

import java.util.UUID

data class PageRecipient(
    val id: UUID,
    val name: String,
    val email: String,
)
