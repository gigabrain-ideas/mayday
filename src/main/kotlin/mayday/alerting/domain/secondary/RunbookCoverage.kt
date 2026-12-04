package mayday.alerting.domain.secondary

import mayday.alerting.domain.model.Alert
import mayday.shared.domain.model.Actor

/** Port that the agents context implements: the approved runbook that an automated agent follows on this alert and that lets it resolve the alert. */
interface RunbookCoverage {
    suspend fun runbookFor(
        alert: Alert,
        agent: Actor,
    ): String?
}
