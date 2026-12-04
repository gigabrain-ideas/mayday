package mayday.organization.domain.secondary

import mayday.organization.domain.model.Project

interface ProjectRepository {
    suspend fun get(id: String): Project?

    suspend fun bySlug(slug: String): Project?

    suspend fun list(): List<Project>

    suspend fun save(project: Project)

    suspend fun delete(id: String)
}
