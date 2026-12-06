package mayday.oncall.domain.model

import java.time.Instant
import java.time.LocalTime
import java.util.UUID

/**
 * Participants take turns: period k starts at [startsAt] + k × [periodLength] [periodUnit], counted in the time zone of the schedule,
 * so a handoff at 09:00 stays at 09:00 local time across daylight saving changes. The rotation is on call only in its [windows].
 */
data class ScheduleRotation(
    val name: String = "",
    val startsAt: Instant,
    val periodLength: Int = 1,
    val periodUnit: PeriodUnit = PeriodUnit.WEEKS,
    /** User ids in rotation order. */
    val participants: List<UUID> = emptyList(),
    /** Daily windows in the time zone of the schedule. Empty: the whole day. */
    val windows: List<DailyWindow> = emptyList(),
)

/** From [start] to [end] each day, local time. An [end] at or before [start] ends on the next day. */
data class DailyWindow(
    val start: LocalTime,
    val end: LocalTime,
)
