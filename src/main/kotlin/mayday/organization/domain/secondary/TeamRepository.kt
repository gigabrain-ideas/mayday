package mayday.organization.domain.secondary

import mayday.organization.domain.model.Team

interface TeamRepository {
    suspend fun get(id: String): Team?

    suspend fun byAlertLabel(label: String): Team?

    suspend fun list(): List<Team>

    suspend fun save(team: Team)

    suspend fun delete(id: String)
}
