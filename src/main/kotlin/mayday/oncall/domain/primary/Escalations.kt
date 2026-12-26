package mayday.oncall.domain.primary

import mayday.oncall.domain.model.Escalation
import mayday.oncall.domain.model.EscalationPolicy
import mayday.oncall.domain.model.EscalationPolicyInput
import mayday.organization.domain.model.Principal
import java.util.UUID

/** Escalation policies and the escalation of each alert that needs a person. */
interface Escalations {
    suspend fun create(input: EscalationPolicyInput): EscalationPolicy

    suspend fun update(
        id: UUID,
        input: EscalationPolicyInput,
        expectedVersion: Long?,
    ): EscalationPolicy

    suspend fun delete(id: UUID)

    /** Pages the next level now. An alert without an escalation starts the team default policy at level 1. */
    suspend fun escalateNow(alertId: UUID): Escalation

    /**
     * Pages the next level of the due escalations, at most 5000; the next tick takes the rest. Then pages for the alerts of the last
     * hour that should have paged and did not. Returns the number of escalations handled.
     */
    suspend fun tick(): Int
}
