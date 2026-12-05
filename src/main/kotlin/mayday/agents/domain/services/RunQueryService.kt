package mayday.agents.domain.services

import mayday.agents.domain.model.AgentRun
import mayday.agents.domain.primary.RunQueries
import mayday.agents.domain.secondary.RunRepository
import mayday.organization.domain.services.CanRead
import mayday.shared.domain.model.NotFound
import org.springframework.stereotype.Service
import java.util.UUID

@Service
class RunQueryService(
    private val runs: RunRepository,
) : RunQueries {
    @CanRead
    override suspend fun runsFor(subjectId: UUID): List<AgentRun> = runs.bySubject(subjectId).sortedByDescending { it.createdAt }

    @CanRead
    override suspend fun recentRuns(limit: Int): List<AgentRun> = runs.recent(limit.coerceIn(1, 200))

    @CanRead
    override suspend fun run(id: UUID): AgentRun = runs.get(id) ?: throw NotFound("Agent run")
}
