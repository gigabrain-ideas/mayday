package mayday.agents.application.scheduling

import kotlinx.coroutines.runBlocking
import mayday.MaydayProperties
import mayday.agents.domain.primary.AgentRuns
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component

/** Marks agent runs that stopped reporting as failed. */
@Component
class RunReaper(
    private val runs: AgentRuns,
    private val props: MaydayProperties,
) {
    @Scheduled(fixedDelayString = "\${mayday.agents.reap-interval}", initialDelayString = "\${mayday.agents.reap-interval}")
    fun reap() = runBlocking { runs.reapStale(props.agents.staleAfter) }
}
