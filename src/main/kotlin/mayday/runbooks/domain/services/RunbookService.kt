package mayday.runbooks.domain.services

import mayday.alerting.domain.model.Alert
import mayday.audit.domain.model.AuditCategory
import mayday.audit.domain.model.AuditTarget
import mayday.audit.domain.primary.AuditTrail
import mayday.audit.domain.services.record
import mayday.directory.domain.primary.Directory
import mayday.identity.domain.model.Principal
import mayday.identity.domain.services.Access
import mayday.identity.domain.services.CanRead
import mayday.identity.domain.services.CanWrite
import mayday.identity.domain.services.audit
import mayday.identity.domain.services.caller
import mayday.runbooks.domain.model.AlertMatch
import mayday.runbooks.domain.model.Runbook
import mayday.runbooks.domain.model.RunbookInput
import mayday.runbooks.domain.model.RunbookStatus
import mayday.runbooks.domain.primary.Runbooks
import mayday.runbooks.domain.secondary.RunbookRepository
import mayday.shared.domain.model.Conflict
import mayday.shared.domain.model.DomainEvent
import mayday.shared.domain.model.Forbidden
import mayday.shared.domain.model.Ids
import mayday.shared.domain.model.Invalid
import mayday.shared.domain.model.NotFound
import mayday.shared.domain.secondary.EventPublisher
import org.springframework.stereotype.Service
import java.time.Clock

private const val MAX_TOOLS = 50
private val TOOL_NAME = Regex("^[A-Za-z0-9_.:-]{1,64}$")

@Service
class RunbookService(
    private val runbooks: RunbookRepository,
    private val directory: Directory,
    private val events: EventPublisher,
    private val clock: Clock,
    private val audit: AuditTrail,
) : Runbooks {
    @CanRead
    override suspend fun list(teamRef: String): List<Runbook> {
        return runbooks.byTeam(directory.team(teamRef).id).sortedBy { it.title.lowercase() }
    }

    @CanRead
    override suspend fun get(id: String): Runbook = runbooks.get(id) ?: throw NotFound("Runbook")

    @CanWrite
    override suspend fun create(input: RunbookInput): Runbook {
        val by = caller()
        val team = directory.team(input.teamId)
        val now = clock.instant()
        val rb = validated(Runbook(Ids.new(), team.id, input.title.trim(), input.body.trim(), input.match.trimmed(), input.allowedTools.map { it.trim() }.distinct(),
            createdBy = by.actor, createdAt = now, updatedAt = now))
        runbooks.save(rb, null)
        changed("runbook.created", by, rb)
        return rb
    }

    @CanWrite
    override suspend fun update(id: String, input: RunbookInput, expectedVersion: Long?): Runbook {
        val by = caller()
        val cur = runbooks.get(id) ?: throw NotFound("Runbook")
        if (cur.approved) requireOwner(by, cur.teamId)
        if (expectedVersion != null && expectedVersion != cur.version) throw Conflict("The runbook changed. Reload and try again.")
        val next = validated(cur.copy(title = input.title.trim(), body = input.body.trim(), match = input.match.trimmed(),
            allowedTools = input.allowedTools.map { it.trim() }.distinct(), status = RunbookStatus.DRAFT, approvedBy = null, approvedAt = null,
            updatedAt = clock.instant(), version = cur.version + 1))
        runbooks.save(next, cur.version)
        changed("runbook.updated", by, next)
        return next
    }

    @CanWrite
    override suspend fun approve(id: String, expectedVersion: Long): Runbook {
        val by = caller()
        val cur = runbooks.get(id) ?: throw NotFound("Runbook")
        requireOwner(by, cur.teamId)
        if (by.user == null || by.isAgent) throw Forbidden("Only a person can approve a runbook for agentic use")
        if (expectedVersion != cur.version) throw Conflict("The runbook changed. Read it again before you approve it.")
        if (cur.approved) throw Conflict("The runbook is already approved")
        val now = clock.instant()
        val next = cur.copy(status = RunbookStatus.APPROVED, approvedBy = by.actor, approvedAt = now, revokedBy = null, revokedAt = null,
            updatedAt = now, version = cur.version + 1)
        runbooks.save(next, cur.version)
        changed("runbook.approved", by, next)
        return next
    }

    @CanWrite
    override suspend fun revoke(id: String): Runbook {
        val by = caller()
        val cur = runbooks.get(id) ?: throw NotFound("Runbook")
        requireOwner(by, cur.teamId)
        if (!cur.approved) throw Conflict("The runbook is not approved")
        val now = clock.instant()
        val next = cur.copy(status = RunbookStatus.REVOKED, revokedBy = by.actor, revokedAt = now, updatedAt = now, version = cur.version + 1)
        runbooks.save(next, cur.version)
        changed("runbook.revoked", by, next)
        return next
    }

    override suspend fun matchFor(alert: Alert): Runbook? = runbooks.byTeam(alert.teamId)
        .filter { it.covers(alert) }
        .maxWithOrNull(compareBy<Runbook>({ it.match.criteria }, { it.approvedAt }))

    override suspend fun approved(id: String): Runbook? = runbooks.get(id)?.takeIf { it.approved }

    private suspend fun requireOwner(by: Principal, teamId: String) {
        val team = directory.teamOrNull(teamId)
        if (!Access.isTeamAdmin(by, teamId, team?.projectId)) throw Forbidden("Only team owners approve, revoke or change approved runbooks")
    }

    private fun AlertMatch.trimmed() = AlertMatch(source.trim(), labels.mapKeys { it.key.trim() }.mapValues { it.value.trim() }, fingerprint.trim())

    private fun validated(rb: Runbook): Runbook {
        if (rb.title.isBlank()) throw Invalid("Title is required")
        if (rb.body.isBlank()) throw Invalid("The procedure is required")
        if (rb.match.criteria == 0) throw Invalid("Name the type of alert: a source, labels or a fingerprint pattern")
        if (rb.match.labels.keys.any { it.isBlank() }) throw Invalid("A label needs a name")
        if (rb.allowedTools.size > MAX_TOOLS) throw Invalid("A runbook allows at most $MAX_TOOLS tools")
        rb.allowedTools.firstOrNull { !TOOL_NAME.matches(it) }?.let { throw Invalid("'$it' is not a tool name") }
        return rb
    }

    private suspend fun changed(type: String, by: Principal, rb: Runbook) {
        audit.record(AuditCategory.AGENT, type, by.audit(), AuditTarget("runbook", rb.id, rb.title),
            mapOf("team" to rb.teamId, "status" to rb.status.name, "version" to rb.version.toString(), "tools" to rb.allowedTools.joinToString(",")), listOf(rb.teamId))
        events.publish(DomainEvent(type, rb.id, clock.instant(), listOf(rb.teamId), mapOf("status" to rb.status.name)))
    }
}
