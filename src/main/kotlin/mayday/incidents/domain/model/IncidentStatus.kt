package mayday.incidents.domain.model

enum class IncidentStatus(
    val open: Boolean,
) {
    INVESTIGATING(true),
    IDENTIFIED(true),
    MONITORING(true),
    RESOLVED(false),
    CLOSED(false),
}
