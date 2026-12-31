package mayday.oncall.domain.services

import mayday.alerting.domain.model.Alert
import mayday.alerting.domain.model.AlertStatus
import mayday.alerting.domain.primary.AlertQueries
import mayday.alerting.domain.secondary.AlertLifecycle
import mayday.oncall.domain.model.Escalation
import mayday.oncall.domain.model.EscalationPage
import mayday.oncall.domain.model.EscalationPolicy
import mayday.oncall.domain.model.EscalationPolicyInput
import mayday.oncall.domain.model.EscalationStatus
import mayday.oncall.domain.model.EscalationTarget
import mayday.oncall.domain.model.PageNotice
import mayday.oncall.domain.model.PageRecipient
import mayday.oncall.domain.model.TargetKind
import mayday.oncall.domain.primary.Escalations
import mayday.oncall.domain.primary.OnCallSchedules
import mayday.oncall.domain.secondary.EscalationPolicyRepository
import mayday.oncall.domain.secondary.EscalationRepository
import mayday.oncall.domain.secondary.Pager
import mayday.oncall.domain.secondary.sendToEach
import mayday.organization.domain.model.Principal
import mayday.organization.domain.model.Team
import mayday.organization.domain.primary.Access
import mayday.organization.domain.primary.CanRead
import mayday.organization.domain.primary.CanWrite
import mayday.organization.domain.primary.Identity
import mayday.organization.domain.primary.Organization
import mayday.organization.domain.primary.asCaller
import mayday.organization.domain.primary.caller
import mayday.policy.domain.model.Keys
import mayday.policy.domain.primary.PolicyReader
import mayday.shared.domain.model.Conflict
import mayday.shared.domain.model.DomainEvent
import mayday.shared.domain.model.Forbidden
import mayday.shared.domain.model.Ids
import mayday.shared.domain.model.Invalid
import mayday.shared.domain.model.NotFound
import mayday.shared.domain.model.Severity
import mayday.shared.domain.secondary.EventPublisher
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import java.util.logging.Level
import java.util.logging.Logger

private const val MAX_LEVELS = 10
private const val MAX_TARGETS = 10
private const val MAX_REPEAT = 9
private const val TICK_BATCH = 500
private const val MAX_BATCHES = 10
private val CLAIM_LEASE: Duration = Duration.ofSeconds(30)

/** Alert intake pages in this time. After it, the tick starts an escalation that intake did not start. */
private val LOST_AFTER: Duration = Duration.ofSeconds(30)
private val LOST_UNTIL: Duration = Duration.ofHours(1)
private val log = Logger.getLogger("mayday.oncall")

@Service
class EscalationService(
    private val policies: EscalationPolicyRepository,
    private val escalations: EscalationRepository,
    private val alerts: AlertQueries,
    private val onCall: OnCallSchedules,
    private val identity: Identity,
    private val directory: Organization,
    private val settings: PolicyReader,
    private val events: EventPublisher,
    private val clock: Clock,
    private val pagers: List<Pager>?,
) : Escalations,
    AlertLifecycle {
    override suspend fun create(input: EscalationPolicyInput): EscalationPolicy {
        val by = caller()
        val team = directory.team(input.teamId ?: throw Invalid("A team is required"))
        requireOwner(by, team)
        val now = clock.instant()
        val p =
            validated(
                EscalationPolicy(
                    Ids.new(),
                    team.id,
                    input.name.trim(),
                    input.description.trim(),
                    input.levels,
                    input.repeat,
                    input.teamDefault,
                    now,
                    now,
                ),
            )
        policies.save(p, null)
        if (p.teamDefault) clearOtherDefaults(p)
        changed(p.teamId, p.id)
        return p
    }

    override suspend fun update(
        id: UUID,
        input: EscalationPolicyInput,
        expectedVersion: Long?,
    ): EscalationPolicy {
        val by = caller()
        val cur = policies.get(id) ?: throw NotFound("Escalation policy")
        requireOwner(by, directory.team(cur.teamId))
        if (expectedVersion != null &&
            expectedVersion != cur.version
        ) {
            throw Conflict("The escalation policy changed. Reload and try again.")
        }
        val p =
            validated(
                cur.copy(
                    name = input.name.trim(),
                    description = input.description.trim(),
                    levels = input.levels,
                    repeat = input.repeat,
                    teamDefault = input.teamDefault,
                    updatedAt = clock.instant(),
                    version = cur.version + 1,
                ),
            )
        policies.save(p, cur.version)
        if (p.teamDefault) clearOtherDefaults(p)
        changed(p.teamId, p.id)
        return p
    }

    override suspend fun delete(id: UUID) {
        val by = caller()
        val p = policies.get(id) ?: throw NotFound("Escalation policy")
        requireOwner(by, directory.team(p.teamId))
        policies.delete(p.id)
        changed(p.teamId, p.id)
    }

    @CanWrite
    override suspend fun escalateNow(alertId: UUID): Escalation {
        val by = caller()
        val alert = alerts.get(alertId)
        if (!alert.waitsForHuman) throw Invalid("Only an alert that waits for a person can be escalated")
        val cur = escalations.get(alert.id)
        if (cur == null || cur.status != EscalationStatus.ACTIVE) {
            val policy = defaultPolicy(alert.teamIds) ?: throw Invalid("No team of the alert has a default escalation policy")
            return begin(alert, policy, cur, manual = true) ?: throw Conflict("The escalation changed. Reload and try again.")
        }
        val policy = policies.get(cur.policyId) ?: throw Invalid("The escalation policy was deleted")
        return advance(cur, alert, policy, manual = true) ?: throw Conflict("The escalation changed. Reload and try again.")
    }

    override suspend fun opened(alert: Alert) {
        retryLostRace("Start the escalation of alert ${alert.id}") { startEscalation(alert) }
    }

    private suspend fun startEscalation(alert: Alert) {
        val min = settings.severity(Keys.ESCALATION_MIN_SEVERITY, alert.teamIds) ?: return
        if (!alert.severity.atLeast(min)) return
        val policy = defaultPolicy(alert.teamIds) ?: return
        val cur = escalations.get(alert.id)
        if (cur?.status == EscalationStatus.ACTIVE) return
        begin(alert, policy, cur, manual = false)
    }

    /** An alert that had the paging severity before was paged then, so the raise pages nobody again. */
    override suspend fun severityRaised(
        alert: Alert,
        from: Severity,
    ) {
        retryLostRace("Start the escalation of alert ${alert.id} after a raise") {
            val min = settings.severity(Keys.ESCALATION_MIN_SEVERITY, alert.teamIds)
            if (min != null && !from.atLeast(min)) startEscalation(alert)
        }
    }

    override suspend fun closed(alert: Alert) {
        val status = if (alert.status == AlertStatus.RESOLVED) EscalationStatus.RESOLVED else EscalationStatus.ACKNOWLEDGED
        stop(alert.id, status)
    }

    /** Starts the team default policy at level 1 when no escalation is active, at any severity. An active escalation goes on. */
    override suspend fun needsHuman(alert: Alert) {
        if (!alert.waitsForHuman) return
        retryLostRace("Page a person for alert ${alert.id}") {
            val cur = escalations.get(alert.id)
            if (cur?.status == EscalationStatus.ACTIVE) return@retryLostRace
            val policy = defaultPolicy(alert.teamIds) ?: return@retryLostRace
            begin(alert, policy, cur, manual = false)
        }
    }

    override suspend fun tick(): Int {
        var handled = 0
        repeat(MAX_BATCHES) {
            val batch = pageDue()
            handled += batch
            if (batch < TICK_BATCH) return handled + startLost()
        }
        return handled + startLost()
    }

    /**
     * Starts the escalations that alert intake did not start, for example because the database was busy or Mayday stopped.
     * A policy that changed after the alert started to fire pages nobody for it. Returns the number of escalations started.
     */
    private suspend fun startLost(): Int {
        val now = clock.instant()
        var started = 0
        for ((teamIds, lost) in escalations.unpaged(now.minus(LOST_UNTIL), now.minus(LOST_AFTER)).groupBy { it.teamIds }) {
            val min = settings.severity(Keys.ESCALATION_MIN_SEVERITY, teamIds) ?: continue
            val severe = lost.filter { it.severity.atLeast(min) }
            if (severe.isEmpty()) continue
            val policy = defaultPolicy(teamIds) ?: continue
            for (l in severe.filterNot { policy.updatedAt.isAfter(it.firingSince) }) {
                retryLostRace("Start the lost escalation of alert ${l.id}") {
                    val alert = alertOrNull(l.id)?.takeIf { it.waitsForHuman } ?: return@retryLostRace
                    log.warning("Alert ${l.id} fires since ${l.firingSince} and paged nobody. Its escalation starts now.")
                    startEscalation(alert)
                    started++
                }
            }
        }
        return started
    }

    private suspend fun pageDue(): Int {
        val due = escalations.claimDue(clock.instant(), TICK_BATCH, CLAIM_LEASE)
        for (e in due) {
            runCatching {
                val alert = alertOrNull(e.id)
                val policy = policies.get(e.policyId)
                when {
                    alert == null || policy == null -> {
                        stop(e.id, EscalationStatus.CANCELLED)
                    }

                    !alert.waitsForHuman -> {
                        stop(
                            e.id,
                            if (alert.status ==
                                AlertStatus.RESOLVED
                            ) {
                                EscalationStatus.RESOLVED
                            } else {
                                EscalationStatus.ACKNOWLEDGED
                            },
                        )
                    }

                    else -> {
                        advance(e, alert, policy, manual = false)
                    }
                }
            }.onFailure {
                log.log(
                    Level.WARNING,
                    "Escalation of alert ${e.id} failed; it is due again in ${CLAIM_LEASE.seconds} seconds",
                    it,
                )
            }
        }
        return due.size
    }

    private suspend fun alertOrNull(id: UUID): Alert? =
        try {
            asCaller(Principal.system) { alerts.get(id) }
        } catch (_: NotFound) {
            null
        }

    private suspend fun begin(
        alert: Alert,
        policy: EscalationPolicy,
        cur: Escalation?,
        manual: Boolean,
    ): Escalation? {
        val now = clock.instant()
        val base =
            Escalation(
                alert.id,
                policy.teamId,
                policy.id,
                EscalationStatus.ACTIVE,
                0,
                0,
                null,
                cur?.pages.orEmpty(),
                now,
                now,
                (cur?.version ?: 0) + 1,
            )
        return pageLevel(base, cur?.version, alert, policy, manual)
    }

    private suspend fun advance(
        cur: Escalation,
        alert: Alert,
        policy: EscalationPolicy,
        manual: Boolean,
    ): Escalation? {
        val now = clock.instant()
        var level = cur.level + 1
        var cycle = cur.cycle
        if (level >= policy.levels.size) {
            if (cycle >= policy.repeat) {
                val done = cur.copy(status = EscalationStatus.EXHAUSTED, nextAt = null, updatedAt = now, version = cur.version + 1)
                if (!trySave(done, cur.version)) return null
                events.publish(
                    DomainEvent(
                        "alert.escalation_exhausted",
                        alert.id,
                        now,
                        alert.teamIds,
                        mapOf("policyId" to policy.id.toString()),
                    ),
                )
                return done
            }
            level = 0
            cycle++
        }
        return pageLevel(
            cur.copy(level = level, cycle = cycle, updatedAt = now, version = cur.version + 1),
            cur.version,
            alert,
            policy,
            manual,
        )
    }

    /** Saves the page first, then delivers it. A conflict means another instance paged this level: nothing is sent. */
    private suspend fun pageLevel(
        next: Escalation,
        expectedVersion: Long?,
        alert: Alert,
        policy: EscalationPolicy,
        manual: Boolean,
    ): Escalation? {
        // The precision that stores keep, so markFailed finds the page again.
        val now = clock.instant().truncatedTo(ChronoUnit.MICROS)
        val lvl = policy.levels[next.level]
        val recipients = resolve(lvl.targets, now)
        val page = EscalationPage(now, next.level + 1, next.cycle, recipients.map { it.id }, manual)
        val nextAt = if (recipients.isEmpty()) now else now.plus(Duration.ofMinutes(lvl.delayMinutes.toLong()))
        val saved = next.copy(nextAt = nextAt, pages = next.pages + page)
        if (!trySave(saved, expectedVersion)) return null
        events.publish(
            DomainEvent(
                "alert.paged",
                alert.id,
                now,
                alert.teamIds,
                mapOf("level" to page.level.toString(), "cycle" to page.cycle.toString(), "userIds" to page.userIds.joinToString(",")),
            ),
        )
        if (recipients.isEmpty()) return saved
        try {
            val notice =
                PageNotice(
                    alert.id,
                    alert.title,
                    alert.severity,
                    policy.teamId,
                    policy.id,
                    policy.name,
                    page.level,
                    page.cycle,
                    manual,
                    recipients,
                )
            sendToEach(pagers.orEmpty()) { it.page(notice) }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            log.log(Level.WARNING, "Page of alert ${alert.id} (level ${page.level}) was not delivered", e)
            val failed = markFailed(alert.id, page) ?: saved
            events.publish(
                DomainEvent(
                    "alert.page_failed",
                    alert.id,
                    clock.instant(),
                    alert.teamIds,
                    mapOf("level" to page.level.toString(), "cycle" to page.cycle.toString(), "reason" to e.javaClass.simpleName),
                ),
            )
            return failed
        }
        return saved
    }

    /** A page is sent at most once. A failed delivery stays on the escalation, so nobody reads "paged" for a page that never arrived. */
    private suspend fun markFailed(
        alertId: UUID,
        page: EscalationPage,
    ): Escalation? {
        repeat(3) {
            val cur = escalations.get(alertId) ?: return null
            val pages = cur.pages.map { if (it == page) it.copy(failed = true) else it }
            if (pages == cur.pages) return cur
            val next = cur.copy(pages = pages, version = cur.version + 1)
            if (trySave(next, cur.version)) return next
        }
        return null
    }

    private suspend fun resolve(
        targets: List<EscalationTarget>,
        at: Instant,
    ): List<PageRecipient> {
        val ids = LinkedHashSet<UUID>()
        for (t in targets) {
            when (t.kind) {
                TargetKind.USER -> ids += t.id
                TargetKind.SCHEDULE -> onCall.onCallFor(t.id, at)?.let { ids += it }
            }
        }
        val users = identity.byIds(ids).associateBy { it.id }
        return ids.mapNotNull { id -> users[id]?.takeIf { !it.disabled }?.let { PageRecipient(it.id, it.name, it.email) } }
    }

    private suspend fun stop(
        alertId: UUID,
        status: EscalationStatus,
    ) {
        repeat(3) {
            val cur = escalations.get(alertId) ?: return
            if (cur.status != EscalationStatus.ACTIVE) return
            if (trySave(
                    cur.copy(status = status, nextAt = null, updatedAt = clock.instant(), version = cur.version + 1),
                    cur.version,
                )
            ) {
                return
            }
        }
    }

    private suspend fun trySave(
        e: Escalation,
        expectedVersion: Long?,
    ): Boolean =
        try {
            escalations.save(e, expectedVersion)
            true
        } catch (c: Conflict) {
            false
        }

    /** The default policy of the first team of the alert that has one. */
    private suspend fun defaultPolicy(teamIds: List<UUID>) =
        teamIds.firstNotNullOfOrNull { t -> policies.byTeam(t).firstOrNull { it.teamDefault && it.levels.isNotEmpty() } }

    private suspend fun clearOtherDefaults(p: EscalationPolicy) {
        val others =
            retryLostRace("Read the escalation policies of team ${p.teamId}") { policies.byTeam(p.teamId).map { it.id } - p.id }.orEmpty()
        for (id in others) {
            retryLostRace("Save escalation policy $id without the team default") {
                val o = policies.get(id)?.takeIf { it.teamDefault } ?: return@retryLostRace
                policies.save(o.copy(teamDefault = false, updatedAt = clock.instant(), version = o.version + 1), o.version)
            }
        }
    }

    private fun requireOwner(
        by: Principal,
        team: Team,
    ) {
        Access.requireWrite(by)
        if (!Access.managesOnCall(by, team)) throw Forbidden("Only team owners change escalation policies")
    }

    private suspend fun validated(p: EscalationPolicy): EscalationPolicy {
        if (p.name.isBlank()) throw Invalid("Name is required")
        if (p.levels.isEmpty() || p.levels.size > MAX_LEVELS) throw Invalid("A policy has 1 to $MAX_LEVELS levels")
        if (p.repeat !in 0..MAX_REPEAT) throw Invalid("Repeat must be from 0 to $MAX_REPEAT")
        val maxDelay = settings.int(Keys.ESCALATION_MAX_ACK_MINUTES, listOf(p.teamId))
        p.levels.forEachIndexed { i, lvl ->
            val n = i + 1
            if (lvl.targets.isEmpty() || lvl.targets.size > MAX_TARGETS) throw Invalid("Level $n must have 1 to $MAX_TARGETS targets")
            if (lvl.delayMinutes < 1) throw Invalid("The delay of level $n must be at least 1 minute")
            if (lvl.delayMinutes >
                maxDelay
            ) {
                throw Invalid("The delay of level $n can be at most $maxDelay minutes (escalation.max_ack_minutes)")
            }
            if (lvl.targets.size != lvl.targets.toSet().size) throw Invalid("Level $n has the same target twice")
            for (t in lvl.targets) {
                when (t.kind) {
                    TargetKind.SCHEDULE -> {
                        if (!onCall.exists(t.id)) throw Invalid("Unknown schedule ${t.id}")
                    }

                    TargetKind.USER -> {
                        val u = identity.byIds(listOf(t.id)).firstOrNull() ?: throw Invalid("Unknown user ${t.id}")
                        if (u.disabled) throw Invalid("${u.name} is disabled")
                    }
                }
            }
        }
        return p
    }

    private suspend fun changed(
        teamId: UUID,
        policyId: UUID,
    ) = events.publish(DomainEvent("escalation.changed", policyId, clock.instant(), listOf(teamId)))
}
