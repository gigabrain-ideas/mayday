package mayday.incidents.domain.model

import kotlinx.serialization.Serializable
import mayday.shared.domain.model.Actor
import mayday.shared.domain.model.Invalid
import mayday.shared.domain.model.Severity
import mayday.shared.domain.model.Ts

@Serializable
data class Incident(
    val id: String,
    val number: Long,
    val key: String,
    val title: String,
    val description: String = "",
    val severity: Severity,
    val status: IncidentStatus = IncidentStatus.INVESTIGATING,
    val teamIds: List<String>,
    val commanderId: String? = null,
    val impactStartedAt: Ts? = null,
    val impactEndedAt: Ts? = null,
    val discoveredAt: Ts? = null,
    val reportedAt: Ts,
    val acknowledgedAt: Ts? = null,
    val resolvedAt: Ts? = null,
    val postmortemRequired: Boolean = false,
    val postmortemDueAt: Ts? = null,
    val postmortem: Postmortem? = null,
    val resolutionNotes: String = "",
    val runbook: Runbook? = null,
    val alertIds: List<String> = emptyList(),
    val labels: Map<String, String> = emptyMap(),
    val createdBy: Actor,
    val createdAt: Ts,
    val updatedAt: Ts,
    val version: Long = 1,
) {
    init {
        if (title.isBlank()) throw Invalid("Title is required")
        if (teamIds.isEmpty()) throw Invalid("At least one responder team is required")
        if (impactStartedAt != null && impactEndedAt != null && impactEndedAt.isBefore(impactStartedAt)) {
            throw Invalid("Impact end must be after impact start")
        }
    }

    val isOpen: Boolean get() = status.open
}
