package mayday.incidents.domain.model

import java.time.Instant
import mayday.shared.domain.model.Actor
import mayday.shared.domain.model.Invalid
import mayday.shared.domain.model.Severity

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
    val impactStartedAt: Instant? = null,
    val impactEndedAt: Instant? = null,
    val discoveredAt: Instant? = null,
    val reportedAt: Instant,
    val acknowledgedAt: Instant? = null,
    val resolvedAt: Instant? = null,
    val postmortemRequired: Boolean = false,
    val postmortemDueAt: Instant? = null,
    val postmortem: Postmortem? = null,
    val resolutionNotes: String = "",
    val runbook: Runbook? = null,
    val alertIds: List<String> = emptyList(),
    val labels: Map<String, String> = emptyMap(),
    val createdBy: Actor,
    val createdAt: Instant,
    val updatedAt: Instant,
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
