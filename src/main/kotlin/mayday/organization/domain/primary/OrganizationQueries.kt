package mayday.organization.domain.primary

import mayday.organization.domain.model.Project
import mayday.organization.domain.model.Team

/** The lists of projects and teams that a caller with read access sees. */
interface OrganizationQueries {
    suspend fun projects(): List<Project>

    suspend fun teams(): List<Team>
}
