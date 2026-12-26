package mayday.oncall.domain.secondary

import mayday.oncall.domain.model.Escalation
import mayday.oncall.domain.model.EscalationPage
import mayday.oncall.domain.model.UnpagedAlert
import java.time.Duration
import java.time.Instant
import java.util.UUID

interface EscalationRepository {
    suspend fun get(id: UUID): Escalation?

    /** Pages only grow: a save adds the new pages at the end and keeps each earlier one, where only [EscalationPage.failed] can change. */
    suspend fun save(
        escalation: Escalation,
        expectedVersion: Long?,
    )

    /**
     * Claims up to [limit] ACTIVE escalations with [Escalation.nextAt] at or before [at], earliest first. A claim moves nextAt to
     * at + [lease] and saves a new version, so other instances skip it; a claim that is not handled is due again after the lease.
     */
    suspend fun claimDue(
        at: Instant,
        limit: Int,
        lease: Duration,
    ): List<Escalation>

    /**
     * The alerts that started to fire from [from] up to and including [to] and have no escalation that started since then, the
     * oldest first. An alert that nobody has to be paged for is one of them, too.
     */
    suspend fun unpaged(
        from: Instant,
        to: Instant,
    ): List<UnpagedAlert>
}
