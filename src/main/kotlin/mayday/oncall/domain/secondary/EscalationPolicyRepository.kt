package mayday.oncall.domain.secondary

import mayday.oncall.domain.model.EscalationPolicy

interface EscalationPolicyRepository {
    suspend fun get(id: String): EscalationPolicy?

    suspend fun byTeam(teamId: String): List<EscalationPolicy>

    suspend fun save(
        policy: EscalationPolicy,
        expectedVersion: Long?,
    )

    suspend fun delete(id: String)
}
