package mayday.shared.infrastructure.json

import kotlinx.serialization.Serializable
import mayday.organization.domain.model.Project

@Serializable
data class ProjectJson(
    val id: String,
    val name: String,
    val description: String = "",
    val createdAt: Ts,
)

fun Project.toJson() = ProjectJson(id = id, name = name, description = description, createdAt = createdAt)
