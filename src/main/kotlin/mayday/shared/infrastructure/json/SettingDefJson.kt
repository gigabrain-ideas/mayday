package mayday.shared.infrastructure.json

import kotlinx.serialization.Serializable
import mayday.policy.domain.model.Scope
import mayday.policy.domain.model.SettingDef
import mayday.policy.domain.model.SettingType
import mayday.policy.domain.model.Strictness

@Serializable
data class SettingDefJson(
    val key: String,
    val label: String,
    val description: String,
    val type: SettingType,
    val default: String,
    val scopes: Set<Scope>,
    val strictness: Strictness,
    val min: Int? = null,
    val max: Int? = null,
)

fun SettingDef.toJson() =
    SettingDefJson(
        key = key,
        label = label,
        description = description,
        type = type,
        default = default,
        scopes = scopes,
        strictness = strictness,
        min = min,
        max = max,
    )
