package mayday.organization.domain.services

import mayday.organization.domain.primary.CanRead
import mayday.organization.domain.primary.Organization
import mayday.organization.domain.primary.OrganizationQueries
import mayday.organization.domain.secondary.ProjectRepository
import org.springframework.stereotype.Service

@Service
class OrganizationQueryService(
    private val projects: ProjectRepository,
    private val directory: Organization,
) : OrganizationQueries {
    @CanRead
    override suspend fun projects() = projects.list().sortedBy { it.name.lowercase() }

    @CanRead
    override suspend fun teams() = directory.teams()
}
