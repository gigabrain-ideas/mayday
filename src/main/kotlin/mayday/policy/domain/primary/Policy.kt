package mayday.policy.domain.primary

import mayday.organization.domain.model.Principal
import mayday.policy.domain.model.ChangeRequest
import mayday.policy.domain.model.ChangeRequestStatus
import mayday.policy.domain.model.EffectiveSetting
import mayday.policy.domain.model.Enforcement
import mayday.policy.domain.model.Scope
import mayday.policy.domain.model.SettingDef
import mayday.policy.domain.model.SettingValue
import mayday.shared.domain.model.Severity

/** The effective settings that other contexts obey. With several teams, the strictest value wins. */
interface PolicyReader {
    suspend fun effective(teamIds: List<String>): Map<String, String>

    suspend fun bool(
        key: String,
        teamIds: List<String>,
    ): Boolean

    suspend fun int(
        key: String,
        teamIds: List<String>,
    ): Int

    suspend fun severity(
        key: String,
        teamIds: List<String>,
    ): Severity?

    suspend fun string(key: String): String
}

/** Settings at organization, project and team level, their enforcement, and change requests. */
interface Policy : PolicyReader {
    fun schema(): List<SettingDef>

    suspend fun raw(
        scope: Scope,
        scopeId: String,
    ): List<SettingValue>

    suspend fun effectiveAt(
        scope: Scope,
        scopeId: String,
    ): List<EffectiveSetting>

    suspend fun set(
        scope: Scope,
        scopeId: String,
        key: String,
        value: String,
        enforcement: Enforcement,
    ): SettingValue

    suspend fun clear(
        scope: Scope,
        scopeId: String,
        key: String,
    )

    suspend fun requestChange(
        scope: Scope,
        scopeId: String,
        key: String,
        proposed: String,
        reason: String,
    ): ChangeRequest

    suspend fun changeRequests(status: ChangeRequestStatus?): List<ChangeRequest>

    suspend fun decide(
        id: String,
        approve: Boolean,
        note: String,
    ): ChangeRequest
}
