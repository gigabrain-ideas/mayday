package mayday.shared.infrastructure.json

import kotlinx.serialization.Serializable
import mayday.policy.domain.model.EffectiveSetting
import mayday.policy.domain.model.Enforcement
import mayday.policy.domain.model.Scope

@Serializable
data class EffectiveSettingJson(
    val key: String,
    val value: String,
    val source: Scope?,
    val enforcedBy: Scope? = null,
    val enforcement: Enforcement = Enforcement.NONE,
    val enforcedValue: String? = null,
)

fun EffectiveSetting.toJson() =
    EffectiveSettingJson(
        key = key,
        value = value,
        source = source,
        enforcedBy = enforcedBy,
        enforcement = enforcement,
        enforcedValue = enforcedValue,
    )
