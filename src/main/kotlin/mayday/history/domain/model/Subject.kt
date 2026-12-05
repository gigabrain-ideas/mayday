package mayday.history.domain.model

import java.util.UUID

enum class SubjectType { ALERT, INCIDENT }

/** The alert or incident that a history belongs to. */
data class Subject(
    val type: SubjectType,
    val id: UUID,
) {
    val key: String get() = "${type.name}:$id"

    companion object {
        fun alert(id: UUID) = Subject(SubjectType.ALERT, id)

        fun incident(id: UUID) = Subject(SubjectType.INCIDENT, id)
    }
}
