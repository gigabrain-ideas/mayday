package mayday.escalation.application.scheduling

import kotlinx.coroutines.runBlocking
import mayday.escalation.domain.primary.Escalations
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component

private const val BATCH = 500

/** Pages the next level of escalations that nobody acknowledged in time. A full batch runs the next one at once. */
@Component
class EscalationTicker(private val escalations: Escalations) {
    @Scheduled(fixedDelayString = "\${mayday.escalation.tick-interval}", initialDelayString = "\${mayday.escalation.tick-interval}")
    fun tick() = runBlocking { while (escalations.tick() >= BATCH) Unit }
}
