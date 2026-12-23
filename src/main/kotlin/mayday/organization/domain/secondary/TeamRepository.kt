package mayday.organization.domain.secondary

import mayday.organization.domain.model.Team
import java.util.UUID

interface TeamRepository {
    suspend fun get(id: UUID): Team?

    suspend fun byAlertLabel(label: String): Team?

    /** In creation order. */
    suspend fun list(): List<Team>

    suspend fun save(team: Team)

    /**
     * Fails with Conflict when an alert, incident, alert definition, runbook (also as its proposer or amender), schedule, escalation
     * policy, change request or agent trigger refers to the team. The settings and the memberships of the team go with it.
     */
    suspend fun delete(id: UUID)
}
