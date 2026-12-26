package mayday.organization.domain.secondary

import mayday.organization.domain.model.Project
import java.util.UUID

interface ProjectRepository {
    suspend fun get(id: UUID): Project?

    /** In creation order. */
    suspend fun list(): List<Project>

    suspend fun save(project: Project)

    /** Fails with Conflict when a team or a change request refers to the project. The settings and the admins of the project go with it. */
    suspend fun delete(id: UUID)
}
