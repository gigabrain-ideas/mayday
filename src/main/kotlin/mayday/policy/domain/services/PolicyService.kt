package mayday.policy.domain.services

import mayday.audit.domain.model.AuditCategory
import mayday.audit.domain.model.AuditTarget
import mayday.audit.domain.primary.AuditTrail
import mayday.audit.domain.services.record
import mayday.organization.domain.model.Principal
import mayday.organization.domain.primary.Organization
import mayday.organization.domain.services.Access
import mayday.organization.domain.services.CanRead
import mayday.organization.domain.services.CanWrite
import mayday.organization.domain.services.IsAdmin
import mayday.organization.domain.services.audit
import mayday.organization.domain.services.caller
import mayday.policy.domain.model.ChangeRequest
import mayday.policy.domain.model.ChangeRequestStatus
import mayday.policy.domain.model.EffectiveSetting
import mayday.policy.domain.model.Enforcement
import mayday.policy.domain.model.ORG_ID
import mayday.policy.domain.model.SEVERITY_NONE
import mayday.policy.domain.model.Scope
import mayday.policy.domain.model.SettingCatalog
import mayday.policy.domain.model.SettingDef
import mayday.policy.domain.model.SettingValue
import mayday.policy.domain.model.settingId
import mayday.policy.domain.primary.Policy
import mayday.policy.domain.secondary.ChangeRequestRepository
import mayday.policy.domain.secondary.OrgSettingListener
import mayday.policy.domain.secondary.SettingRepository
import mayday.shared.domain.model.DomainEvent
import mayday.shared.domain.model.Forbidden
import mayday.shared.domain.model.Ids
import mayday.shared.domain.model.Invalid
import mayday.shared.domain.model.NotFound
import mayday.shared.domain.model.Severity
import mayday.shared.domain.secondary.EventBus
import org.springframework.context.annotation.Lazy
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

@Service
class PolicyService(
    private val settings: SettingRepository,
    private val requests: ChangeRequestRepository,
    private val directory: Organization,
    private val events: EventBus,
    private val clock: Clock,
    private val audit: AuditTrail,
    @Lazy private val listeners: List<OrgSettingListener>,
) : Policy,
    AutoCloseable {
    /**
     * The cache remembers the generation it was read at. A change during the read moves the generation on, so the old read is not used.
     * [CACHE_TTL] bounds the age of a snapshot: a `setting.changed` event from another replica can be lost.
     */
    private class Snapshot(
        val generation: Long,
        val values: Map<String, SettingValue>,
        val readAt: Instant,
    )

    private val generation = AtomicLong()
    private val cache = AtomicReference<Snapshot?>()
    private val subscription =
        events.subscribe {
            if (it.type == SETTING_CHANGED ||
                it.type == EventBus.RESYNC
            ) {
                generation.incrementAndGet()
            }
        }

    override fun close() = subscription.close()

    private suspend fun index(): Map<String, SettingValue> {
        val g = generation.get()
        val now = clock.instant()
        cache.get()?.takeIf { it.generation == g && it.readAt.plus(CACHE_TTL).isAfter(now) }?.let { return it.values }
        return settings.all().associateBy { it.id }.also { cache.set(Snapshot(g, it, now)) }
    }

    override fun schema() = SettingCatalog.defs

    @CanRead
    override suspend fun raw(
        scope: Scope,
        scopeId: UUID?,
    ): List<SettingValue> {
        val id = normalizeScopeId(scope, scopeId)
        return index().values.filter { it.scope == scope && it.scopeId == id }
    }

    @CanRead
    override suspend fun effectiveAt(
        scope: Scope,
        scopeId: UUID?,
    ): List<EffectiveSetting> = resolve(scope, normalizeScopeId(scope, scopeId))

    private suspend fun resolve(
        scope: Scope,
        scopeId: UUID?,
    ): List<EffectiveSetting> {
        val idx = index()
        val levels = chain(scope, scopeId)
        return SettingCatalog.defs.map { def -> SettingRules.resolve(def, levels, idx) }
    }

    override suspend fun effective(teamIds: List<UUID>): Map<String, String> {
        if (teamIds.isEmpty()) return resolve(Scope.ORG, null).associate { it.key to it.value }
        val perTeam = teamIds.map { t -> resolve(Scope.TEAM, t).associate { it.key to it.value } }
        return SettingCatalog.defs.associate { def ->
            def.key to perTeam.map { it.getValue(def.key) }.reduce { a, b -> SettingRules.stricter(def, a, b) }
        }
    }

    override suspend fun bool(
        key: String,
        teamIds: List<UUID>,
    ) = effective(teamIds)[key] == "true"

    override suspend fun int(
        key: String,
        teamIds: List<UUID>,
    ) = effective(teamIds)[key]?.toIntOrNull() ?: SettingCatalog.def(key).default.toInt()

    override suspend fun severity(
        key: String,
        teamIds: List<UUID>,
    ): Severity? = effective(teamIds)[key]?.takeIf { it != SEVERITY_NONE }?.let { Severity.valueOf(it) }

    override suspend fun string(key: String) = effective(emptyList())[key] ?: SettingCatalog.def(key).default

    override suspend fun set(
        scope: Scope,
        scopeId: UUID?,
        key: String,
        value: String,
        enforcement: Enforcement,
    ): SettingValue {
        val by = caller()
        val def = SettingCatalog.def(key)
        val id = normalizeScopeId(scope, scopeId)
        requireScope(def, scope)
        requireManage(by, scope, id)
        if (enforcement != Enforcement.NONE && !Access.isAdmin(by)) throw Forbidden("Only administrators can enforce settings")
        val normalized = SettingRules.validate(def, value)
        val parent = SettingRules.resolve(def, chain(scope, id).dropLast(1), index())
        if (!Access.isAdmin(by)) SettingRules.checkConstraint(def, parent, normalized)
        val sv = SettingValue(scope, id, key, normalized, enforcement, exception = false, updatedBy = by.actor, updatedAt = clock.instant())
        val before = index()[sv.id]
        settings.save(sv)
        audit.record(
            AuditCategory.POLICY,
            "setting.set",
            by.audit(),
            AuditTarget("setting", sv.id, key),
            buildMap {
                put("scope", scope.name)
                put("scopeId", id?.toString() ?: ORG_ID)
                put("key", key)
                put("value", normalized)
                put("enforcement", enforcement.name)
                before?.let {
                    put("previous", it.value)
                    put("previousEnforcement", it.enforcement.name)
                }
            },
            teamsOf(scope, id),
        )
        changed(sv)
        return sv
    }

    override suspend fun clear(
        scope: Scope,
        scopeId: UUID?,
        key: String,
    ) {
        val by = caller()
        SettingCatalog.def(key)
        val id = normalizeScopeId(scope, scopeId)
        requireManage(by, scope, id)
        val existing = index()[settingId(scope, id, key)] ?: return
        if (existing.enforcement != Enforcement.NONE &&
            !Access.isAdmin(by)
        ) {
            throw Forbidden("Only administrators can remove an enforced setting")
        }
        settings.delete(existing)
        audit.record(
            AuditCategory.POLICY,
            "setting.removed",
            by.audit(),
            AuditTarget("setting", existing.id, key),
            mapOf(
                "scope" to scope.name,
                "scopeId" to (id?.toString() ?: ORG_ID),
                "key" to key,
                "previous" to existing.value,
                "previousEnforcement" to existing.enforcement.name,
            ),
            teamsOf(scope, id),
        )
        changed(existing)
    }

    @CanWrite
    override suspend fun requestChange(
        scope: Scope,
        scopeId: UUID?,
        key: String,
        proposed: String,
        reason: String,
    ): ChangeRequest {
        val by = caller()
        val def = SettingCatalog.def(key)
        val id = normalizeScopeId(scope, scopeId)
        requireScope(def, scope)
        val cr =
            ChangeRequest(
                Ids.new(),
                scope,
                id,
                key,
                SettingRules.validate(def, proposed),
                reason.trim(),
                requestedBy = by.actor,
                createdAt = clock.instant(),
            )
        requests.save(cr)
        audit.record(
            AuditCategory.POLICY,
            "change_request.created",
            by.audit(),
            AuditTarget("change_request", cr.id, key),
            mapOf("scope" to scope.name, "scopeId" to (id?.toString() ?: ORG_ID), "key" to key, "proposed" to cr.proposedValue),
            teamsOf(scope, id),
        )
        events.publish(DomainEvent("change_request.created", cr.id, clock.instant()))
        return cr
    }

    @CanRead
    override suspend fun changeRequests(status: ChangeRequestStatus?) = requests.list(status).sortedByDescending { it.createdAt }

    @IsAdmin
    override suspend fun decide(
        id: UUID,
        approve: Boolean,
        note: String,
    ): ChangeRequest {
        val by = caller()
        val cr = requests.get(id) ?: throw NotFound("Change request")
        if (cr.status != ChangeRequestStatus.PENDING) throw Invalid("This request is already decided")
        if (approve) {
            val sv =
                SettingValue(
                    cr.scope,
                    cr.scopeId,
                    cr.key,
                    cr.proposedValue,
                    Enforcement.NONE,
                    exception = true,
                    updatedBy = by.actor,
                    updatedAt = clock.instant(),
                )
            settings.save(sv)
            changed(sv)
        }
        val decided =
            cr.copy(
                status = if (approve) ChangeRequestStatus.APPROVED else ChangeRequestStatus.REJECTED,
                decidedBy = by.actor,
                decidedAt = clock.instant(),
                decisionNote = note.trim(),
            )
        requests.save(decided)
        audit.record(
            AuditCategory.POLICY,
            if (approve) "change_request.approved" else "change_request.rejected",
            by.audit(),
            AuditTarget("change_request", cr.id, cr.key),
            mapOf(
                "scope" to cr.scope.name,
                "scopeId" to (cr.scopeId?.toString() ?: ORG_ID),
                "key" to cr.key,
                "proposed" to cr.proposedValue,
                "requestedBy" to cr.requestedBy.ref,
            ),
            teamsOf(cr.scope, cr.scopeId),
        )
        events.publish(DomainEvent("change_request.decided", cr.id, clock.instant()))
        return decided
    }

    /** Every replica drops its cache on the event. Organization listeners react on this instance only. */
    private suspend fun changed(value: SettingValue) {
        generation.incrementAndGet()
        events.publish(DomainEvent(SETTING_CHANGED, null, clock.instant(), data = mapOf("key" to value.key, "setting" to value.id)))
        if (value.scope == Scope.ORG) listeners.forEach { it.orgSettingChanged(value.key) }
    }

    private suspend fun chain(
        scope: Scope,
        scopeId: UUID?,
    ): List<Pair<Scope, UUID?>> =
        when (scope) {
            Scope.ORG -> {
                listOf(Scope.ORG to null)
            }

            Scope.PROJECT -> {
                listOf(Scope.ORG to null, Scope.PROJECT to scopeId)
            }

            Scope.TEAM -> {
                val team = scopeId?.let { directory.teamOrNull(it) }
                listOfNotNull(Scope.ORG to null, team?.projectId?.let { Scope.PROJECT to it }, Scope.TEAM to scopeId)
            }
        }

    private fun teamsOf(
        scope: Scope,
        id: UUID?,
    ) = if (scope == Scope.TEAM) listOfNotNull(id) else emptyList()

    private fun requireScope(
        def: SettingDef,
        scope: Scope,
    ) {
        if (scope !in def.scopes) throw Invalid("'${def.key}' cannot be set at ${scope.name.lowercase()} level")
    }

    private suspend fun normalizeScopeId(
        scope: Scope,
        scopeId: UUID?,
    ): UUID? =
        when (scope) {
            Scope.ORG -> null
            Scope.PROJECT -> directory.project(scopeId ?: throw Invalid("A project id is required")).id
            Scope.TEAM -> directory.team(scopeId ?: throw Invalid("A team id is required")).id
        }

    private suspend fun requireManage(
        by: Principal,
        scope: Scope,
        scopeId: UUID?,
    ) {
        val ok =
            when (scope) {
                Scope.ORG -> Access.isAdmin(by)
                Scope.PROJECT -> scopeId != null && Access.isProjectAdmin(by, scopeId)
                Scope.TEAM -> scopeId != null && Access.isTeamAdmin(by, scopeId, directory.team(scopeId).projectId)
            }
        if (!ok) throw Forbidden("You cannot change settings at this level")
    }

    companion object {
        const val SETTING_CHANGED = "setting.changed"
        val CACHE_TTL: Duration = Duration.ofSeconds(30)
    }
}
