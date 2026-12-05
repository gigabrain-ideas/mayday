package mayday.oncall.domain.secondary

import mayday.oncall.domain.model.Schedule
import java.util.UUID

interface ScheduleRepository {
    suspend fun get(id: UUID): Schedule?

    suspend fun byTeam(teamId: UUID): List<Schedule>

    suspend fun list(): List<Schedule>

    suspend fun save(
        schedule: Schedule,
        expectedVersion: Long?,
    )

    suspend fun delete(id: UUID)
}
