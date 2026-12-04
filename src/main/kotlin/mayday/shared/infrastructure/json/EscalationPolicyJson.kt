package mayday.shared.infrastructure.json

import kotlinx.serialization.Serializable
import mayday.oncall.domain.model.EscalationPolicy

@Serializable
data class EscalationPolicyJson(
    val id: String,
    val teamId: String,
    val name: String,
    val description: String = "",
    val levels: List<EscalationLevelJson>,
    val repeat: Int = 0,
    val teamDefault: Boolean = false,
    val createdAt: Ts,
    val updatedAt: Ts,
    val version: Long = 1,
)

fun EscalationPolicy.toJson() =
    EscalationPolicyJson(
        id = id,
        teamId = teamId,
        name = name,
        description = description,
        levels = levels.map { it.toJson() },
        repeat = repeat,
        teamDefault = teamDefault,
        createdAt = createdAt,
        updatedAt = updatedAt,
        version = version,
    )
