package mayday.organization.domain.services

import mayday.organization.domain.model.Project
import mayday.organization.domain.model.Team
import mayday.organization.domain.model.alertLabelOf
import mayday.organization.domain.model.validAlertLabel
import mayday.organization.domain.primary.Organization
import mayday.organization.domain.secondary.ProjectRepository
import mayday.organization.domain.secondary.TeamRepository
import mayday.shared.domain.model.Conflict
import mayday.shared.domain.model.Ids
import mayday.shared.domain.model.Invalid
import mayday.shared.domain.model.NotFound
import org.springframework.stereotype.Service
import java.time.Clock

@Service
class OrganizationService(
    private val projects: ProjectRepository,
    private val teams: TeamRepository,
    private val clock: Clock,
) : Organization {
    override suspend fun projects() = projects.list().sortedBy { it.name.lowercase() }

    override suspend fun teams() = teams.list().sortedBy { it.name.lowercase() }

    override suspend fun project(id: String) = projects.get(id) ?: throw NotFound("Project")

    override suspend fun team(id: String) = teamOrNull(id) ?: throw NotFound("Team")

    override suspend fun teamOrNull(id: String) = teams.get(id)

    override suspend fun teamByAlertLabel(label: String) =
        teams.byAlertLabel(label.trim())
            ?: throw NotFound("Team", "No team has the alert label '$label'. Set the team label of the alert to the alert label of a team.")

    override suspend fun teamsWithGroups() = teams.list().filter { it.groups.isNotEmpty() }

    override suspend fun freeAlertLabel(name: String): String {
        val base = alertLabelOf(name).take(58)
        if (teams.byAlertLabel(base) == null) return base
        return (2..10_000).asSequence().map { "$base-$it" }.first { teams.byAlertLabel(it) == null }
    }

    override suspend fun createProject(
        name: String,
        description: String,
    ): Project {
        if (name.isBlank()) throw Invalid("Name is required")
        return Project(Ids.new(), name.trim(), description, clock.instant()).also { projects.save(it) }
    }

    override suspend fun updateProject(
        id: String,
        name: String?,
        description: String?,
    ): Project {
        val p = project(id)
        return p
            .copy(name = name?.trim()?.ifEmpty { null } ?: p.name, description = description ?: p.description)
            .also { projects.save(it) }
    }

    override suspend fun deleteProject(id: String) {
        val p = project(id)
        if (teams.list().any { it.projectId == p.id }) throw Conflict("Move or delete the teams of this project first")
        projects.delete(p.id)
    }

    override suspend fun createTeam(
        name: String,
        alertLabel: String?,
        projectId: String?,
        description: String,
        memberGroups: Set<String>,
        ownerGroups: Set<String>,
    ): Team {
        val s = validAlertLabel(alertLabel ?: alertLabelOf(name))
        if (teams.byAlertLabel(s) != null) throw Conflict("The alert label '$s' belongs to another team")
        if (name.isBlank()) throw Invalid("Name is required")
        val pid = projectId?.let { project(it).id }
        return Team(
            Ids.new(),
            s,
            name.trim(),
            pid,
            description,
            clock.instant(),
            clean(memberGroups),
            clean(ownerGroups),
        ).also { teams.save(it) }
    }

    override suspend fun updateTeam(
        id: String,
        name: String?,
        projectId: String?,
        description: String?,
    ): Team {
        val t = team(id)
        val pid =
            when {
                projectId == null -> t.projectId
                projectId.isEmpty() -> null
                else -> project(projectId).id
            }
        return t
            .copy(name = name?.trim()?.ifEmpty { null } ?: t.name, projectId = pid, description = description ?: t.description)
            .also { teams.save(it) }
    }

    override suspend fun renameTeam(
        id: String,
        name: String,
    ) = team(id).copy(name = name.trim()).also { teams.save(it) }

    override suspend fun setTeamGroups(
        id: String,
        memberGroups: Set<String>,
        ownerGroups: Set<String>,
    ) = team(id).copy(memberGroups = clean(memberGroups), ownerGroups = clean(ownerGroups)).also { teams.save(it) }

    override suspend fun deleteTeam(id: String) = teams.delete(team(id).id)

    private fun clean(groups: Set<String>) = groups.map { it.trim() }.filter { it.isNotEmpty() }.toSet()
}
