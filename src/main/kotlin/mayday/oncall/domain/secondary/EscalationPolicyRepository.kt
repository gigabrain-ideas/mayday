package mayday.oncall.domain.secondary

import mayday.oncall.domain.model.EscalationPolicy
import java.util.UUID

interface EscalationPolicyRepository {
    suspend fun get(id: UUID): EscalationPolicy?

    /** In creation order. */
    suspend fun byTeam(teamId: UUID): List<EscalationPolicy>

    suspend fun save(
        policy: EscalationPolicy,
        expectedVersion: Long?,
    )

    /** Fails with Conflict when an escalation refers to the policy. */
    suspend fun delete(id: UUID)
}
