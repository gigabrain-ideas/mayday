package mayday.oncall.application.scheduling

import mayday.oncall.domain.primary.Escalations
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component

/** Pages the next level of escalations that nobody acknowledged in time. */
@Component
class EscalationTicker(
    private val escalations: Escalations,
) {
    @Scheduled(fixedDelayString = "\${mayday.escalation.tick-interval}", initialDelayString = "\${mayday.escalation.tick-interval}")
    suspend fun tick() {
        escalations.tick()
    }
}
