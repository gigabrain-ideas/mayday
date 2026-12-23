package mayday.organization.domain.primary

import mayday.organization.domain.model.Project
import mayday.organization.domain.model.Team
import mayday.organization.domain.model.TeamGroups
import java.util.UUID

/** Only administrators change projects and teams. */
interface OrganizationAdmin {
    suspend fun createProject(
        name: String,
        description: String = "",
    ): Project

    suspend fun updateProject(
        id: UUID,
        name: String?,
        description: String?,
    ): Project

    /** A project that still has teams is not deleted. */
    suspend fun deleteProject(id: UUID)

    /** The people in [groups] become members at once. */
    suspend fun createTeam(
        name: String,
        alertLabel: String?,
        projectId: UUID?,
        description: String = "",
        groups: TeamGroups? = null,
    ): Team

    /**
     * [keepProject] keeps the project. Else [projectId] is the new project, and null removes it. [groups] replaces the identity provider
     * groups and the rights of the people follow; null keeps the groups.
     */
    suspend fun updateTeam(
        id: UUID,
        name: String?,
        projectId: UUID?,
        description: String?,
        keepProject: Boolean = false,
        groups: TeamGroups? = null,
    ): Team

    suspend fun deleteTeam(id: UUID)
}
