package mayday.oncall.domain.model

import java.time.Instant
import java.util.UUID

/** Who is on call for the teams. Later rotations win over earlier ones where their windows overlap, and overrides win over rotations. */
data class Schedule(
    val id: UUID,
    /** The teams that service the schedule. At least one. */
    val teamIds: List<UUID>,
    val name: String,
    val timeZone: String = "UTC",
    val rotations: List<ScheduleRotation> = emptyList(),
    val description: String = "",
    val createdAt: Instant,
    val updatedAt: Instant,
    val version: Long = 1,
) {
    val participants: Set<UUID> get() = rotations.flatMapTo(LinkedHashSet()) { it.participants }
}
