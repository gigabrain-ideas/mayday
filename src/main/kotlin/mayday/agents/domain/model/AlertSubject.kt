package mayday.agents.domain.model

import mayday.alerting.domain.model.Alert
import mayday.runbooks.domain.model.Runbook

data class AlertSubject(
    val alert: Alert,
    override val runbook: Runbook? = null,
) : RunSubject
