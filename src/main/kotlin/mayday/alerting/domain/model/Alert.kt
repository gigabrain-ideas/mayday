package mayday.alerting.domain.model

import kotlinx.serialization.Serializable
import mayday.shared.domain.model.Actor
import mayday.shared.domain.model.Severity
import mayday.shared.domain.model.Ts

@Serializable
data class Alert(
    val id: String,
    val fingerprint: String,
    val source: String,
    val title: String,
    val description: String = "",
    val severity: Severity,
    val status: AlertStatus = AlertStatus.FIRING,
    val teamId: String,
    val labels: Map<String, String> = emptyMap(),
    val externalUrl: String? = null,
    val incidentId: String? = null,
    val firstSeenAt: Ts,
    val lastSeenAt: Ts,
    val count: Long = 1,
    val acknowledgedBy: Actor? = null,
    val resolvedAt: Ts? = null,
    val resolvedBy: Actor? = null,
    /** The approved runbook that an automated agent followed when it resolved the alert. */
    val resolvedUnderRunbook: String? = null,
    val updates: List<AlertUpdate> = emptyList(),
    val version: Long = 1,
) {
    /**
     * Paging goes on until a person acknowledges: the alert fires, only an automated agent acknowledged it, or an automated agent
     * resolved it with no approved runbook that covers it and no person acknowledged it before.
     */
    val waitsForHuman: Boolean
        get() = when (status) {
            AlertStatus.FIRING -> true
            AlertStatus.ACKNOWLEDGED -> acknowledgedBy?.automated == true
            AlertStatus.RESOLVED -> resolvedBy?.automated == true && resolvedUnderRunbook == null && acknowledgedBy?.automated != false
        }
}
