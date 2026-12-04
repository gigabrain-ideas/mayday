package mayday.shared.infrastructure.json

import kotlinx.serialization.Serializable
import mayday.oncall.domain.model.Escalation
import mayday.oncall.domain.model.EscalationStatus

@Serializable
data class EscalationJson(
    val id: String,
    val teamId: String,
    val policyId: String,
    val status: EscalationStatus,
    val level: Int = 0,
    val cycle: Int = 0,
    val nextAt: Ts? = null,
    val pages: List<EscalationPageJson> = emptyList(),
    val startedAt: Ts,
    val updatedAt: Ts,
    val version: Long = 1,
)

fun Escalation.toJson() =
    EscalationJson(
        id = id,
        teamId = teamId,
        policyId = policyId,
        status = status,
        level = level,
        cycle = cycle,
        nextAt = nextAt,
        pages = pages.map { it.toJson() },
        startedAt = startedAt,
        updatedAt = updatedAt,
        version = version,
    )
