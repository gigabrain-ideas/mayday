package mayday.policy.domain.services

import mayday.policy.domain.model.EffectiveSetting
import mayday.policy.domain.model.Enforcement
import mayday.policy.domain.model.SEVERITY_NONE
import mayday.policy.domain.model.Scope
import mayday.policy.domain.model.SettingDef
import mayday.policy.domain.model.SettingLocked
import mayday.policy.domain.model.SettingType
import mayday.policy.domain.model.SettingValue
import mayday.policy.domain.model.Strictness
import mayday.policy.domain.model.settingId
import mayday.shared.domain.model.Invalid
import mayday.shared.domain.model.Severity
import java.util.UUID

/** How values are checked, compared and inherited from organization to project to team. */
object SettingRules {
    fun validate(
        def: SettingDef,
        value: String,
    ): String {
        val v = value.trim()
        return when (def.type) {
            SettingType.BOOL -> {
                when (v.lowercase()) {
                    "true", "1", "yes", "on" -> "true"
                    "false", "0", "no", "off" -> "false"
                    else -> throw Invalid("'${def.label}' must be true or false")
                }
            }

            SettingType.INT -> {
                val n = v.toIntOrNull() ?: throw Invalid("'${def.label}' must be a number")
                if ((def.min != null && n < def.min) || (def.max != null && n > def.max)) {
                    throw Invalid("'${def.label}' must be between ${def.min} and ${def.max}")
                }
                n.toString()
            }

            SettingType.SEVERITY -> {
                v.uppercase().also {
                    if (it != SEVERITY_NONE &&
                        Severity.entries.none { s -> s.name == it }
                    ) {
                        throw Invalid("'${def.label}' must be SEV1..SEV5 or NONE")
                    }
                }
            }

            SettingType.STRING -> {
                v.also {
                    if (it.isEmpty() || it.length > 16 ||
                        !it.all { c -> c.isLetterOrDigit() }
                    ) {
                        throw Invalid("'${def.label}' must be 1-16 letters or digits")
                    }
                }
            }
        }
    }

    private fun severityCoverage(v: String) = if (v == SEVERITY_NONE) 0 else Severity.valueOf(v).rank

    /** True when [value] is at least as strict as [floor]. */
    fun atLeastAsStrict(
        def: SettingDef,
        value: String,
        floor: String,
    ): Boolean =
        when (def.strictness) {
            Strictness.NONE -> {
                value == floor
            }

            Strictness.TRUE -> {
                value == "true" || floor == "false"
            }

            Strictness.FALSE -> {
                value == "false" || floor == "true"
            }

            Strictness.HIGHER -> {
                if (def.type ==
                    SettingType.SEVERITY
                ) {
                    severityCoverage(value) >= severityCoverage(floor)
                } else {
                    value.toInt() >= floor.toInt()
                }
            }

            Strictness.LOWER -> {
                value.toInt() <= floor.toInt()
            }
        }

    fun stricter(
        def: SettingDef,
        a: String,
        b: String,
    ): String =
        if (def.strictness == Strictness.NONE) {
            a
        } else if (atLeastAsStrict(def, a, b)) {
            a
        } else {
            b
        }

    /** Walks [levels] from the top. An enforced value limits what the levels below it can set, unless an approved exception overrides it. */
    fun resolve(
        def: SettingDef,
        levels: List<Pair<Scope, UUID?>>,
        values: Map<String, SettingValue>,
    ): EffectiveSetting {
        var value = def.default
        var source: Scope? = null
        var constraint: SettingValue? = null
        for ((s, id) in levels) {
            val v = values[settingId(s, id, def.key)] ?: continue
            val accepted =
                when (constraint?.enforcement) {
                    null, Enforcement.NONE -> true
                    Enforcement.LOCKED -> v.exception
                    Enforcement.MINIMUM -> v.exception || atLeastAsStrict(def, v.value, constraint.value)
                }
            if (!accepted) continue
            value = v.value
            source = s
            if (v.enforcement != Enforcement.NONE) constraint = v
        }
        return EffectiveSetting(def.key, value, source, constraint?.scope, constraint?.enforcement ?: Enforcement.NONE, constraint?.value)
    }

    /** True when the enforced value of a parent level permits [value]. */
    fun allows(
        def: SettingDef,
        parent: EffectiveSetting,
        value: String,
    ): Boolean =
        when (parent.enforcement) {
            Enforcement.NONE -> true
            Enforcement.LOCKED -> false
            Enforcement.MINIMUM -> atLeastAsStrict(def, value, parent.enforcedValue!!)
        }

    /** Rejects a value below the enforced value of a parent level. */
    fun checkConstraint(
        def: SettingDef,
        parent: EffectiveSetting,
        value: String,
    ) {
        if (allows(def, parent, value)) return
        throw SettingLocked(
            if (parent.enforcement == Enforcement.LOCKED) {
                "An administrator locked '${def.label}' at ${parent.enforcedBy?.name?.lowercase()} level. Request a change instead."
            } else {
                "'${def.label}' must be at least as strict as ${parent.enforcedValue}. Request a change instead."
            },
        )
    }
}
