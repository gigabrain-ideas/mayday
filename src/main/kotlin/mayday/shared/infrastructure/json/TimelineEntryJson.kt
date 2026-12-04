package mayday.shared.infrastructure.json

import kotlinx.serialization.Serializable
import mayday.history.domain.model.ActivityEntry
import mayday.history.domain.model.ActivityKind
import mayday.history.domain.model.SubjectType

/** An incident history entry as the incident timeline shows it. */
@Serializable
data class TimelineEntryJson(
    val id: String,
    val incidentId: String,
    val at: Ts,
    val kind: ActivityKind,
    val actor: ActorJson,
    val text: String,
    val data: Map<String, String> = emptyMap(),
)

fun ActivityEntry.toJson() =
    TimelineEntryJson(
        id = id,
        incidentId = subject.id,
        at = at,
        kind = kind,
        actor = actor.toJson(),
        text = text,
        data = data,
    )

@Serializable
data class SubjectRefJson(
    val type: SubjectType,
    val id: String,
)

@Serializable
data class ActivityEntryJson(
    val id: String,
    val subject: SubjectRefJson,
    val at: Ts,
    val kind: ActivityKind,
    val actor: ActorJson,
    val text: String,
    val data: Map<String, String> = emptyMap(),
)

fun ActivityEntry.toActivityJson() =
    ActivityEntryJson(
        id = id,
        subject = SubjectRefJson(subject.type, subject.id),
        at = at,
        kind = kind,
        actor = actor.toJson(),
        text = text,
        data = data,
    )
