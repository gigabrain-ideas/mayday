package mayday.history.domain.model

enum class SubjectType { ALERT, INCIDENT }

/** The alert or incident that a history belongs to. */
data class Subject(
    val type: SubjectType,
    val id: String,
) {
    val key: String get() = "${type.name}:$id"

    companion object {
        fun alert(id: String) = Subject(SubjectType.ALERT, id)

        fun incident(id: String) = Subject(SubjectType.INCIDENT, id)
    }
}
