package mayday.escalation.domain.primary

import mayday.escalation.domain.model.Escalation
import mayday.escalation.domain.model.EscalationPolicy

/** Reads of escalation policies and escalations. They carry no domain rule, so they go straight to storage. */
interface EscalationQueries {
    /** The policies of the team (id or slug), the team default first. */
    suspend fun policies(teamId: String): List<EscalationPolicy>

    suspend fun policy(id: String): EscalationPolicy

    suspend fun escalation(alertId: String): Escalation
}
