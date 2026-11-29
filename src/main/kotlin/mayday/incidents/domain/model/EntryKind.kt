package mayday.incidents.domain.model

import kotlinx.serialization.Serializable

@Serializable
enum class EntryKind { NOTE, STATUS, SEVERITY, FIELD, ALERT, AGENT, POSTMORTEM, RUNBOOK, RESOLUTION }
