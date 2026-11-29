package mayday.escalation.ports.secondary

import java.time.Duration
import java.time.Instant
import mayday.escalation.domain.model.Escalation

interface EscalationRepository {
    suspend fun get(id: String): Escalation?
    suspend fun save(escalation: Escalation, expectedVersion: Long?)

    /**
     * Claims up to [limit] ACTIVE escalations with [Escalation.nextAt] at or before [at], earliest first. A claim moves nextAt to
     * at + [lease] and saves a new version, so other instances skip it; a claim that is not handled is due again after the lease.
     */
    suspend fun claimDue(at: Instant, limit: Int, lease: Duration): List<Escalation>

    suspend fun activeByPolicy(policyId: String): List<Escalation>
}
