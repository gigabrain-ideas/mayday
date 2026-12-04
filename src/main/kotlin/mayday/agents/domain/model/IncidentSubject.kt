package mayday.agents.domain.model

import mayday.history.domain.model.ActivityEntry
import mayday.history.domain.model.Subject
import mayday.incidents.domain.model.Incident
import mayday.runbooks.domain.model.Runbook

data class IncidentSubject(
    val incident: Incident,
    val timeline: List<ActivityEntry>,
    override val runbook: Runbook? = null,
) : RunSubject
