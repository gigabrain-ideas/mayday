package mayday.shared.infrastructure.json

import kotlinx.serialization.Serializable
import mayday.policy.domain.model.EffectiveSetting
import mayday.policy.domain.model.Enforcement
import mayday.policy.domain.model.Scope
import mayday.policy.domain.model.SettingPermissions

@Serializable
data class EffectiveSettingJson(
    val key: String,
    val value: String,
    val source: Scope?,
    val enforcedBy: Scope? = null,
    val enforcement: Enforcement = Enforcement.NONE,
    val enforcedValue: String? = null,
    val editable: Boolean? = null,
    val resettable: Boolean? = null,
    val requestable: Boolean? = null,
)

fun EffectiveSetting.toJson(can: SettingPermissions? = null) =
    EffectiveSettingJson(
        key = key,
        value = value,
        source = source,
        enforcedBy = enforcedBy,
        enforcement = enforcement,
        enforcedValue = enforcedValue,
        editable = can?.editable,
        resettable = can?.resettable,
        requestable = can?.requestable,
    )
