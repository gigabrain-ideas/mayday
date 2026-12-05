package mayday.runbooks.domain.services

import mayday.organization.domain.primary.Organization
import mayday.organization.domain.services.CanRead
import mayday.runbooks.domain.model.Runbook
import mayday.runbooks.domain.primary.RunbookQueries
import mayday.runbooks.domain.secondary.RunbookRepository
import mayday.shared.domain.model.NotFound
import org.springframework.stereotype.Service
import java.util.UUID

@Service
class RunbookQueryService(
    private val runbooks: RunbookRepository,
    private val directory: Organization,
) : RunbookQueries {
    @CanRead
    override suspend fun list(teamId: UUID): List<Runbook> = runbooks.byTeam(directory.team(teamId).id).sortedBy { it.title.lowercase() }

    @CanRead
    override suspend fun get(id: UUID): Runbook = runbooks.get(id) ?: throw NotFound("Runbook")
}
