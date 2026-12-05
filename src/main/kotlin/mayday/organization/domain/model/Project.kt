package mayday.organization.domain.model

import java.time.Instant
import java.util.UUID

data class Project(
    val id: UUID,
    val name: String,
    val description: String = "",
    val createdAt: Instant,
)
