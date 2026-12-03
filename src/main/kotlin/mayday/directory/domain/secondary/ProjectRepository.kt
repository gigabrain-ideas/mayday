package mayday.directory.domain.secondary

import mayday.directory.domain.model.Project

interface ProjectRepository {
    suspend fun get(id: String): Project?
    suspend fun bySlug(slug: String): Project?
    suspend fun list(): List<Project>
    suspend fun save(project: Project)
    suspend fun delete(id: String)
}
