package mayday.agents.domain.model

import mayday.incidents.domain.model.Incident
import mayday.incidents.domain.model.TimelineEntry
import mayday.runbooks.domain.model.Runbook

data class IncidentSubject(val incident: Incident, val timeline: List<TimelineEntry>, override val runbook: Runbook? = null) : RunSubject
