package mayday.shared.infrastructure.json

import kotlinx.serialization.Serializable
import mayday.policy.domain.model.Enforcement
import mayday.policy.domain.model.Scope
import mayday.policy.domain.model.SettingValue

@Serializable
data class SettingValueJson(
    val scope: Scope,
    val scopeId: OptionalId,
    val key: String,
    val value: String,
    val enforcement: Enforcement = Enforcement.NONE,
    val exception: Boolean = false,
    val updatedBy: ActorJson,
    val updatedAt: Ts,
)

fun SettingValue.toJson() =
    SettingValueJson(
        scope = scope,
        scopeId = scopeId,
        key = key,
        value = value,
        enforcement = enforcement,
        exception = exception,
        updatedBy = updatedBy.toJson(),
        updatedAt = updatedAt,
    )
