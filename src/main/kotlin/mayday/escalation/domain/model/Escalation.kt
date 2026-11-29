package mayday.escalation.domain.model

import kotlinx.serialization.Serializable
import mayday.shared.domain.model.Ts

/** The escalation of one alert. [id] is the alert id. [level] is the 0-based index of the level paged last. */
@Serializable
data class Escalation(
    val id: String,
    val teamId: String,
    val policyId: String,
    val status: EscalationStatus,
    val level: Int = 0,
    val cycle: Int = 0,
    val nextAt: Ts? = null,
    val pages: List<EscalationPage> = emptyList(),
    val startedAt: Ts,
    val updatedAt: Ts,
    val version: Long = 1,
)
