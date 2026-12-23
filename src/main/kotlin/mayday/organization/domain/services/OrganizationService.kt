package mayday.organization.domain.services

import mayday.organization.domain.primary.Organization
import mayday.organization.domain.secondary.ProjectRepository
import mayday.organization.domain.secondary.TeamRepository
import mayday.shared.domain.model.NotFound
import org.springframework.stereotype.Service
import java.util.UUID

@Service
class OrganizationService(
    private val projects: ProjectRepository,
    private val teams: TeamRepository,
) : Organization {
    override suspend fun projects() = projects.list().sortedBy { it.name.lowercase() }

    override suspend fun teams() = teams.list().sortedBy { it.name.lowercase() }

    override suspend fun project(id: UUID) = projects.get(id) ?: throw NotFound("Project")

    override suspend fun team(id: UUID) = teamOrNull(id) ?: throw NotFound("Team")

    override suspend fun teamOrNull(id: UUID) = teams.get(id)

    override suspend fun teamByAlertLabel(label: String) =
        teams.byAlertLabel(label.trim())
            ?: throw NotFound("Team", "No team has the alert label '$label'. Set the team label of the alert to the alert label of a team.")
}
