package mayday.alerting.domain.model

import mayday.shared.domain.model.Actor
import mayday.shared.domain.model.Severity
import java.time.Instant
import java.util.UUID

data class Alert(
    val id: UUID,
    val fingerprint: String,
    val source: String,
    val title: String,
    val description: String = "",
    val severity: Severity,
    val status: AlertStatus = AlertStatus.FIRING,
    /** The teams that own the alert, the first team first. At least one. */
    val teamIds: List<UUID>,
    val labels: Map<String, String> = emptyMap(),
    val externalUrl: String? = null,
    /** The runbook of the alert rule. The last signal that brings one sets it. */
    val runbookUrl: String? = null,
    val incidentId: UUID? = null,
    val firstSeenAt: Instant,
    val lastSeenAt: Instant,
    /** The last time the alert started to fire: new, or again after a resolve. Null for an alert saved before Mayday kept it. */
    val firingSince: Instant? = null,
    val count: Long = 1,
    val acknowledgedBy: Actor? = null,
    val resolvedAt: Instant? = null,
    val resolvedBy: Actor? = null,
    /** The approved runbook that an automated agent followed when it resolved the alert. */
    val resolvedUnderRunbook: UUID? = null,
    val version: Long = 1,
) {
    /**
     * Paging goes on until a person acknowledges: the alert fires, only an automated agent acknowledged it, or an automated agent
     * resolved it with no approved runbook that covers it and no person acknowledged it before.
     */
    val waitsForHuman: Boolean
        get() =
            when (status) {
                AlertStatus.FIRING -> true
                AlertStatus.ACKNOWLEDGED -> acknowledgedBy?.automated == true
                AlertStatus.RESOLVED -> resolvedBy?.automated == true && resolvedUnderRunbook == null && acknowledgedBy?.automated != false
            }
}
