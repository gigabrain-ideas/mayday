package mayday.oncall.domain.primary

import mayday.oncall.domain.model.Escalation
import mayday.oncall.domain.model.EscalationPolicy
import java.util.UUID

/** Reads of escalation policies and escalations. They carry no domain rule, so they go straight to storage. */
interface EscalationQueries {
    /** The policies of the team, the team default first. */
    suspend fun policies(teamId: UUID): List<EscalationPolicy>

    suspend fun policy(id: UUID): EscalationPolicy

    suspend fun escalation(alertId: UUID): Escalation
}
