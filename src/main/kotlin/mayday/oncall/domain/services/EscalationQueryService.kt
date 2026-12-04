package mayday.oncall.domain.services

import mayday.organization.domain.primary.Organization
import mayday.oncall.domain.model.Escalation
import mayday.oncall.domain.model.EscalationPolicy
import mayday.oncall.domain.primary.EscalationQueries
import mayday.oncall.domain.secondary.EscalationPolicyRepository
import mayday.oncall.domain.secondary.EscalationRepository
import mayday.organization.domain.services.CanRead
import mayday.shared.domain.model.NotFound
import org.springframework.stereotype.Service

@Service
class EscalationQueryService(
    private val policies: EscalationPolicyRepository,
    private val escalations: EscalationRepository,
    private val directory: Organization,
) : EscalationQueries {
    @CanRead
    override suspend fun policies(teamId: String): List<EscalationPolicy> =
        policies.byTeam(directory.team(teamId).id).sortedWith(compareBy({ !it.teamDefault }, { it.name.lowercase() }))

    @CanRead
    override suspend fun policy(id: String): EscalationPolicy = policies.get(id) ?: throw NotFound("Escalation policy")

    @CanRead
    override suspend fun escalation(alertId: String): Escalation = escalations.get(alertId) ?: throw NotFound("Escalation")
}
