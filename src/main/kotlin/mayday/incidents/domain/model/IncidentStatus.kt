package mayday.incidents.domain.model

import kotlinx.serialization.Serializable

@Serializable
enum class IncidentStatus(val open: Boolean) {
    INVESTIGATING(true), IDENTIFIED(true), MONITORING(true), RESOLVED(false), CLOSED(false)
}
