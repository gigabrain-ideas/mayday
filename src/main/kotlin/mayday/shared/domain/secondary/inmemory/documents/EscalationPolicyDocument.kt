package mayday.shared.domain.secondary.inmemory.documents

import kotlinx.serialization.Serializable
import mayday.oncall.domain.model.EscalationPolicy
import mayday.shared.infrastructure.json.Id
import mayday.shared.infrastructure.json.Ts

@Serializable
data class EscalationPolicyDocument(
    val id: Id,
    val teamId: Id,
    val name: String,
    val description: String = "",
    val levels: List<EscalationLevelDocument>,
    val repeat: Int = 0,
    val teamDefault: Boolean = false,
    val createdAt: Ts,
    val updatedAt: Ts,
    val version: Long = 1,
)

fun EscalationPolicy.toDocument() =
    EscalationPolicyDocument(
        id = id,
        teamId = teamId,
        name = name,
        description = description,
        levels = levels.map { it.toDocument() },
        repeat = repeat,
        teamDefault = teamDefault,
        createdAt = createdAt,
        updatedAt = updatedAt,
        version = version,
    )

fun EscalationPolicyDocument.toDomain() =
    EscalationPolicy(
        id = id,
        teamId = teamId,
        name = name,
        description = description,
        levels = levels.map { it.toDomain() },
        repeat = repeat,
        teamDefault = teamDefault,
        createdAt = createdAt,
        updatedAt = updatedAt,
        version = version,
    )
