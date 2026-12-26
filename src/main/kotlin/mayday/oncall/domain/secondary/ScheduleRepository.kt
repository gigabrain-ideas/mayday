package mayday.oncall.domain.secondary

import mayday.oncall.domain.model.Schedule
import java.util.UUID

interface ScheduleRepository {
    suspend fun get(id: UUID): Schedule?

    /** In creation order. */
    suspend fun byTeam(teamId: UUID): List<Schedule>

    /** In creation order. */
    suspend fun list(): List<Schedule>

    suspend fun save(
        schedule: Schedule,
        expectedVersion: Long?,
    )

    /** Deletes the schedule and its overrides together, or fails with Conflict and keeps both when an escalation policy pages the schedule. */
    suspend fun delete(id: UUID)
}
