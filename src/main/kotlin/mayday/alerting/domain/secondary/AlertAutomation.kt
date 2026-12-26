package mayday.alerting.domain.secondary

import mayday.alerting.domain.model.Alert
import mayday.shared.domain.model.Severity

/** Port that the agents context implements to react to alerts. */
interface AlertAutomation {
    suspend fun onAlertCreated(alert: Alert)

    /** A repeated signal raised the severity of a firing alert [from] a less severe one. */
    suspend fun onSeverityRaised(
        alert: Alert,
        from: Severity,
    )
}
