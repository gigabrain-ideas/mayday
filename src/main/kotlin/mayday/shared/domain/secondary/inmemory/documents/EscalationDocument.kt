package mayday.shared.domain.secondary.inmemory.documents

import kotlinx.serialization.Serializable
import mayday.oncall.domain.model.Escalation
import mayday.oncall.domain.model.EscalationStatus
import mayday.shared.infrastructure.json.Id
import mayday.shared.infrastructure.json.Ts

@Serializable
data class EscalationDocument(
    val id: Id,
    val teamId: Id,
    val policyId: Id,
    val status: EscalationStatus,
    val level: Int = 0,
    val cycle: Int = 0,
    val nextAt: Ts? = null,
    val pages: List<EscalationPageDocument> = emptyList(),
    val startedAt: Ts,
    val updatedAt: Ts,
    val version: Long = 1,
)

fun Escalation.toDocument() =
    EscalationDocument(
        id = id,
        teamId = teamId,
        policyId = policyId,
        status = status,
        level = level,
        cycle = cycle,
        nextAt = nextAt,
        pages = pages.map { it.toDocument() },
        startedAt = startedAt,
        updatedAt = updatedAt,
        version = version,
    )

fun EscalationDocument.toDomain() =
    Escalation(
        id = id,
        teamId = teamId,
        policyId = policyId,
        status = status,
        level = level,
        cycle = cycle,
        nextAt = nextAt,
        pages = pages.map { it.toDomain() },
        startedAt = startedAt,
        updatedAt = updatedAt,
        version = version,
    )
