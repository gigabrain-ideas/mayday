package mayday.organization.domain.model

import java.time.Instant

data class Project(
    val id: String,
    val slug: String,
    val name: String,
    val description: String = "",
    val createdAt: Instant,
)
