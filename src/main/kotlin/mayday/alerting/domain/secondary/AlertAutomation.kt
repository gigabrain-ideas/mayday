package mayday.alerting.domain.secondary

import mayday.alerting.domain.model.Alert

/** Port that the agents context implements to react to new alerts. */
interface AlertAutomation {
    suspend fun onAlertCreated(alert: Alert)
}
