package mayday.shared.domain.secondary.inmemory.documents

import kotlinx.serialization.Serializable
import mayday.organization.domain.model.Project
import mayday.shared.infrastructure.json.Ts

@Serializable
data class ProjectDocument(
    val id: String,
    val slug: String,
    val name: String,
    val description: String = "",
    val createdAt: Ts,
)

fun Project.toDocument() = ProjectDocument(id = id, slug = slug, name = name, description = description, createdAt = createdAt)

fun ProjectDocument.toDomain() = Project(id = id, slug = slug, name = name, description = description, createdAt = createdAt)
