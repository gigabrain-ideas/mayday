package mayday.oncall.domain.model

import java.util.UUID

/** An override with the teams of its schedule. */
data class ScheduleOverrideView(
    val override: ScheduleOverride,
    val teamIds: List<UUID>,
)
