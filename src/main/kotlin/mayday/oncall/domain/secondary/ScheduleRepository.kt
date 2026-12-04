package mayday.oncall.domain.secondary

import mayday.oncall.domain.model.Schedule

interface ScheduleRepository {
    suspend fun get(id: String): Schedule?

    suspend fun byTeam(teamId: String): List<Schedule>

    suspend fun list(): List<Schedule>

    suspend fun save(
        schedule: Schedule,
        expectedVersion: Long?,
    )

    suspend fun delete(id: String)
}
