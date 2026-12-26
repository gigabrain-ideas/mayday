package mayday.alerting.domain.secondary

import mayday.alerting.domain.model.Alert
import mayday.shared.domain.model.Severity

/** Port that the escalation context implements: an alert starts or stops needing a human. */
interface AlertLifecycle {
    /** A new alert, or a resolved alert that fires again. */
    suspend fun opened(alert: Alert)

    /** A repeated signal raised the severity of a firing alert [from] a less severe one. */
    suspend fun severityRaised(
        alert: Alert,
        from: Severity,
    )

    /** A person acknowledged the alert, or it was resolved and no person must confirm the resolve. */
    suspend fun closed(alert: Alert)

    /** An agent raised the alert to a person: paging starts when it does not go on already, at any severity. */
    suspend fun needsHuman(alert: Alert)
}
