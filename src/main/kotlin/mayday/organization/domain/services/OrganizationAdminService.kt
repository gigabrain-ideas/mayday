package mayday.organization.domain.services

import mayday.organization.domain.model.Project
import mayday.organization.domain.model.Team
import mayday.organization.domain.model.TeamGroups
import mayday.organization.domain.primary.Organization
import mayday.organization.domain.primary.OrganizationAdmin
import mayday.organization.domain.secondary.ProjectRepository
import mayday.organization.domain.secondary.TeamRepository
import mayday.shared.domain.model.Conflict
import mayday.shared.domain.model.Ids
import mayday.shared.domain.model.Invalid
import org.springframework.stereotype.Service
import java.time.Clock
import java.util.UUID

@Service
class OrganizationAdminService(
    private val projects: ProjectRepository,
    private val teams: TeamRepository,
    private val directory: Organization,
    private val changes: TeamDirectory,
    private val sync: GroupSync,
    private val clock: Clock,
) : OrganizationAdmin {
    @IsAdmin
    override suspend fun createProject(
        name: String,
        description: String,
    ): Project {
        if (name.isBlank()) throw Invalid("Name is required")
        return Project(Ids.new(), name.trim(), description, clock.instant()).also { projects.save(it) }
    }

    @IsAdmin
    override suspend fun updateProject(
        id: UUID,
        name: String?,
        description: String?,
    ): Project {
        val p = directory.project(id)
        return p
            .copy(name = name?.trim()?.ifEmpty { null } ?: p.name, description = description ?: p.description)
            .also { projects.save(it) }
    }

    @IsAdmin
    override suspend fun deleteProject(id: UUID) {
        val p = directory.project(id)
        if (teams.list().any { it.projectId == p.id }) throw Conflict("Move or delete the teams of this project first")
        projects.delete(p.id)
    }

    @IsAdmin
    override suspend fun createTeam(
        name: String,
        alertLabel: String?,
        projectId: UUID?,
        description: String,
        groups: TeamGroups?,
    ): Team {
        val created = changes.createTeam(name, alertLabel, projectId, description)
        return if (groups == null) created else link(created, groups)
    }

    @IsAdmin
    override suspend fun updateTeam(
        id: UUID,
        name: String?,
        projectId: UUID?,
        description: String?,
        keepProject: Boolean,
        groups: TeamGroups?,
    ): Team {
        val t = directory.team(id)
        val pid = if (keepProject) t.projectId else projectId?.let { directory.project(it).id }
        val updated =
            t
                .copy(name = name?.trim()?.ifEmpty { null } ?: t.name, projectId = pid, description = description ?: t.description)
                .also { teams.save(it) }
        return if (groups == null) updated else link(updated, groups)
    }

    @IsAdmin
    override suspend fun deleteTeam(id: UUID) = teams.delete(directory.team(id).id)

    private suspend fun link(
        before: Team,
        groups: TeamGroups,
    ): Team {
        val after = changes.setTeamGroups(before.id, groups.members, groups.owners)
        sync.teamGroupsChanged(after, before.groups)
        return after
    }
}
