package mayday.shared.infrastructure.json

import kotlinx.serialization.Serializable
import mayday.oncall.domain.model.EscalationPolicyInput

@Serializable
data class EscalationPolicyInputJson(
    val teamId: OptionalId = null,
    val name: String,
    val description: String = "",
    val levels: List<EscalationLevelJson> = emptyList(),
    val repeat: Int = 0,
    val teamDefault: Boolean = false,
)

fun EscalationPolicyInput.toJson() =
    EscalationPolicyInputJson(
        teamId = teamId,
        name = name,
        description = description,
        levels = levels.map { it.toJson() },
        repeat = repeat,
        teamDefault = teamDefault,
    )

fun EscalationPolicyInputJson.toDomain() =
    EscalationPolicyInput(
        teamId = teamId,
        name = name,
        description = description,
        levels = levels.map { it.toDomain() },
        repeat = repeat,
        teamDefault = teamDefault,
    )
