package mayday.runbooks.domain.services

import mayday.alerting.domain.model.Alert
import mayday.audit.domain.model.AuditCategory
import mayday.audit.domain.model.AuditTarget
import mayday.audit.domain.primary.AuditTrail
import mayday.audit.domain.services.record
import mayday.organization.domain.model.Principal
import mayday.organization.domain.model.TokenScope
import mayday.organization.domain.primary.Organization
import mayday.organization.domain.services.Access
import mayday.organization.domain.services.CanWrite
import mayday.organization.domain.services.audit
import mayday.organization.domain.services.caller
import mayday.runbooks.domain.model.AlertMatch
import mayday.runbooks.domain.model.Runbook
import mayday.runbooks.domain.model.RunbookApproval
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
    private val directory: Organization,
    private val events: EventPublisher,
    private val clock: Clock,
    private val audit: AuditTrail,
) : Runbooks {
    @CanWrite
    override suspend fun create(input: RunbookInput): Runbook {
        val by = caller()
        val teamIds =
            input.teamIds
                .ifEmpty { throw Invalid("A team is required") }
                .map { directory.team(it).id }
                .distinct()
        val now = clock.instant()
        val rb =
            validated(
                Runbook(
                    Ids.new(),
                    teamIds,
                    input.title.trim(),
                    input.body.trim(),
                    input.match.trimmed(),
                    input.allowedTools.map { it.trim() }.distinct(),
                    proposedByTeam = proposingTeam(by, input.proposingTeam, teamIds),
                    createdBy = by.actor,
                    createdAt = now,
                    updatedAt = now,
                ),
            )
        runbooks.save(rb, null)
        changed("runbook.created", by, rb)
        return rb
    }

    @CanWrite
    override suspend fun update(
        id: String,
        input: RunbookInput,
        expectedVersion: Long?,
    ): Runbook {
        val by = caller()
        val cur = runbooks.get(id) ?: throw NotFound("Runbook")
        val proposing = proposingTeam(by, input.proposingTeam, cur.teamIds)
        if (cur.approved && !isAdmin(by, proposing)) throw Forbidden("Only an admin of the proposing team changes an approved runbook")
        if (expectedVersion != null && expectedVersion != cur.version) throw Conflict("The runbook changed. Reload and try again.")
        val next =
            validated(
                cur.copy(
                    title = input.title.trim(),
                    body = input.body.trim(),
                    match = input.match.trimmed(),
                    allowedTools = input.allowedTools.map { it.trim() }.distinct(),
                    status = RunbookStatus.DRAFT,
                    approvedBy = null,
                    approvedAt = null,
                    proposedByTeam = proposing,
                    proposerApproval = null,
                    amenderApproval = null,
                    updatedAt = clock.instant(),
                    version =
                        cur.version + 1,
                ),
            )
        runbooks.save(next, cur.version)
        changed("runbook.updated", by, next)
        return next
    }

    @CanWrite
    override suspend fun approve(
        id: String,
        expectedVersion: Long,
    ): Runbook {
        val by = caller()
        val cur = runbooks.get(id) ?: throw NotFound("Runbook")
        val user = by.user?.takeUnless { by.isAgent } ?: throw Forbidden("Only a person can approve a runbook for agentic use")
        if (expectedVersion != cur.version) throw Conflict("The runbook changed. Read it again before you approve it.")
        if (cur.approved) throw Conflict("The runbook is already approved")
        val proposing = cur.proposedByTeam
        val asProposer =
            cur.proposerApproval == null &&
                (if (proposing == null) cur.teamIds.any { isAdmin(by, it) } else isAdmin(by, proposing))
        val asAmender = cur.amenderApproval == null && cur.amendedByTeam?.let { isMember(by, it) } == true
        if (!asProposer &&
            !asAmender
        ) {
            throw Forbidden("Only an admin of the proposing team or a member of the team that last amended the runbook approves it")
        }
        val now = clock.instant()
        var next =
            cur.copy(
                proposerApproval = if (asProposer) RunbookApproval(user.id, now) else cur.proposerApproval,
                amenderApproval = if (asAmender) RunbookApproval(user.id, now) else cur.amenderApproval,
                updatedAt = now,
                version = cur.version + 1,
            )
        if (next.approvalsComplete) {
            next =
                next.copy(
                    status = RunbookStatus.APPROVED,
                    approvedBy = by.actor,
                    approvedAt = now,
                    revokedBy = null,
                    revokedAt = null,
                    amendedByTeam = proposing ?: cur.teamIds.first(),
                )
        }
        runbooks.save(next, cur.version)
        changed(if (next.approved) "runbook.approved" else "runbook.approval_added", by, next)
        return next
    }

    @CanWrite
    override suspend fun revoke(id: String): Runbook {
        val by = caller()
        val cur = runbooks.get(id) ?: throw NotFound("Runbook")
        requireOwner(by, cur.teamIds)
        if (!cur.approved) throw Conflict("The runbook is not approved")
        val now = clock.instant()
        val next =
            cur.copy(
                status = RunbookStatus.REVOKED,
                revokedBy = by.actor,
                revokedAt = now,
                updatedAt = now,
                version =
                    cur.version + 1,
            )
        runbooks.save(next, cur.version)
        changed("runbook.revoked", by, next)
        return next
    }

    override suspend fun matchFor(alert: Alert): Runbook? =
        alert.teamIds
            .flatMap { runbooks.byTeam(it) }
            .distinctBy { it.id }
            .filter { it.covers(alert) }
            .maxWithOrNull(compareBy<Runbook>({ it.match.criteria }, { it.approvedAt }))

    override suspend fun approved(id: String): Runbook? = runbooks.get(id)?.takeIf { it.approved }

    private suspend fun isAdmin(
        by: Principal,
        teamId: String,
    ) = Access.isTeamAdmin(by, teamId, directory.teamOrNull(teamId)?.projectId)

    private suspend fun isMember(
        by: Principal,
        teamId: String,
    ) = (by.teams.containsKey(teamId) && by.has(TokenScope.WRITE)) || isAdmin(by, teamId)

    /**
     * The team that proposes a text: [ref] when the caller belongs to it, else the first runbook team of the caller, else the first runbook team.
     * An admin of that team approves the text, so a proposal of an outsider changes nothing alone.
     */
    private suspend fun proposingTeam(
        by: Principal,
        ref: String,
        teamIds: List<String>,
    ): String {
        if (ref.isNotBlank()) {
            val team = directory.team(ref).id
            if (team !in teamIds) throw Invalid("The proposing team must be a team of the runbook")
            if (!isMember(by, team)) throw Forbidden("Only a member of a team proposes a text for it")
            return team
        }
        return teamIds.firstOrNull { by.teams.containsKey(it) } ?: teamIds.first()
    }

    /** A lead of one of the runbook teams. */
    private suspend fun requireOwner(
        by: Principal,
        teamIds: List<String>,
    ) {
        if (teamIds.none {
                Access.isTeamAdmin(by, it, directory.teamOrNull(it)?.projectId)
            }
        ) {
            throw Forbidden("Only a team lead of the runbook approves, revokes or changes an approved runbook")
        }
    }

    private fun AlertMatch.trimmed() =
        AlertMatch(
            source.trim(),
            labels
                .mapKeys {
                    it.key.trim()
                }.mapValues { it.value.trim() },
            fingerprint.trim(),
        )

    private fun validated(rb: Runbook): Runbook {
        if (rb.title.isBlank()) throw Invalid("Title is required")
        if (rb.body.isBlank()) throw Invalid("The procedure is required")
        if (rb.match.criteria == 0) throw Invalid("Name the type of alert: a source, labels or a fingerprint pattern")
        if (rb.match.labels.keys
                .any { it.isBlank() }
        ) {
            throw Invalid("A label needs a name")
        }
        if (rb.allowedTools.size > MAX_TOOLS) throw Invalid("A runbook allows at most $MAX_TOOLS tools")
        rb.allowedTools.firstOrNull { !TOOL_NAME.matches(it) }?.let { throw Invalid("'$it' is not a tool name") }
        return rb
    }

    private suspend fun changed(
        type: String,
        by: Principal,
        rb: Runbook,
    ) {
        audit.record(
            AuditCategory.AGENT,
            type,
            by.audit(),
            AuditTarget("runbook", rb.id, rb.title),
            mapOf(
                "teams" to rb.teamIds.joinToString(","),
                "status" to rb.status.name,
                "version" to rb.version.toString(),
                "tools" to rb.allowedTools.joinToString(","),
            ),
            rb.teamIds,
        )
        events.publish(DomainEvent(type, rb.id, clock.instant(), rb.teamIds, mapOf("status" to rb.status.name)))
    }
}
