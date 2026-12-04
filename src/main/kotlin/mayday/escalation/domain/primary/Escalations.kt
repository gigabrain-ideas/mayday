package mayday.escalation.domain.primary

import mayday.escalation.domain.model.Escalation
import mayday.escalation.domain.model.EscalationPolicy
import mayday.escalation.domain.model.EscalationPolicyInput
import mayday.identity.domain.model.Principal

/** Escalation policies and the escalation of each alert that needs a person. */
interface Escalations {
    suspend fun policies(teamId: String): List<EscalationPolicy>

    suspend fun policy(id: String): EscalationPolicy

    suspend fun create(input: EscalationPolicyInput): EscalationPolicy

    suspend fun update(id: String, input: EscalationPolicyInput, expectedVersion: Long?): EscalationPolicy

    suspend fun delete(id: String)

    suspend fun escalation(alertId: String): Escalation

    /** Pages the next level now. An alert without an escalation starts the team default policy at level 1. */
    suspend fun escalateNow(alertId: String): Escalation

    /** Pages the next level of every due escalation. Returns the number of escalations handled. */
    suspend fun tick(): Int
}
