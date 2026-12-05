package mayday.organization.domain.secondary

import mayday.organization.domain.model.Project
import java.util.UUID

interface ProjectRepository {
    suspend fun get(id: UUID): Project?

    suspend fun list(): List<Project>

    suspend fun save(project: Project)

    suspend fun delete(id: UUID)
}
