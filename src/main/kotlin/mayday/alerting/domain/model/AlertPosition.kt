package mayday.alerting.domain.model

import mayday.shared.domain.model.Ids
import mayday.shared.domain.model.Invalid
import java.time.DateTimeException
import java.time.Instant
import java.util.UUID

/** The place of an alert in time order: when it was first seen, then its id. Its text is the cursor of an alert page. */
data class AlertPosition(
    val firstSeenAt: Instant,
    val id: UUID,
) : Comparable<AlertPosition> {
    constructor(alert: Alert) : this(alert.firstSeenAt, alert.id)

    override fun compareTo(other: AlertPosition) = compareValuesBy(this, other, { it.firstSeenAt }, { it.id.toString() })

    override fun toString() = "$firstSeenAt|$id"

    companion object {
        fun of(cursor: String): AlertPosition {
            val at =
                try {
                    Instant.parse(cursor.substringBefore('|'))
                } catch (_: DateTimeException) {
                    throw Invalid("'$cursor' is not a valid cursor")
                }
            return AlertPosition(at, Ids.of(cursor.substringAfter('|'), "cursor"))
        }
    }
}
