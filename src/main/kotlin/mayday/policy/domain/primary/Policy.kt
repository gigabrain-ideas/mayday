package mayday.policy.domain.primary

import mayday.organization.domain.model.Principal
import mayday.policy.domain.model.ChangeRequest
import mayday.policy.domain.model.ChangeRequestStatus
import mayday.policy.domain.model.EffectiveSetting
import mayday.policy.domain.model.Enforcement
import mayday.policy.domain.model.Scope
import mayday.policy.domain.model.SettingDef
import mayday.policy.domain.model.SettingPermissions
import mayday.policy.domain.model.SettingValue
import mayday.shared.domain.model.Severity
import java.util.UUID

/** The effective settings that other contexts obey. With several teams, the strictest value wins. */
interface PolicyReader {
    suspend fun effective(teamIds: List<UUID>): Map<String, String>

    suspend fun bool(
        key: String,
        teamIds: List<UUID>,
    ): Boolean

    suspend fun int(
        key: String,
        teamIds: List<UUID>,
    ): Int

    suspend fun severity(
        key: String,
        teamIds: List<UUID>,
    ): Severity?

    suspend fun string(key: String): String

    /** The level above the team that does not let the team set [key] to [value], or null. */
    suspend fun refusedBy(
        key: String,
        value: String,
        teamId: UUID,
    ): Scope?
}

/** Settings at organization, project and team level, their enforcement, and change requests. */
interface Policy : PolicyReader {
    fun schema(): List<SettingDef>

    suspend fun raw(
        scope: Scope,
        scopeId: UUID?,
    ): List<SettingValue>

    suspend fun effectiveAt(
        scope: Scope,
        scopeId: UUID?,
    ): List<EffectiveSetting>

    /** What the caller can do with each setting at this level, by key. */
    suspend fun permissions(
        scope: Scope,
        scopeId: UUID?,
    ): Map<String, SettingPermissions>

    suspend fun set(
        scope: Scope,
        scopeId: UUID?,
        key: String,
        value: String,
        enforcement: Enforcement,
    ): SettingValue

    suspend fun clear(
        scope: Scope,
        scopeId: UUID?,
        key: String,
    )

    suspend fun requestChange(
        scope: Scope,
        scopeId: UUID?,
        key: String,
        proposed: String,
        reason: String,
    ): ChangeRequest

    suspend fun changeRequests(status: ChangeRequestStatus?): List<ChangeRequest>

    suspend fun decide(
        id: UUID,
        approve: Boolean,
        note: String,
    ): ChangeRequest
}
