package mayday.shared.domain.secondary.inmemory.documents

import kotlinx.serialization.Serializable
import mayday.history.domain.model.ActivityEntry
import mayday.history.domain.model.ActivityKind
import mayday.history.domain.model.Subject
import mayday.history.domain.model.SubjectType
import mayday.shared.infrastructure.json.Id
import mayday.shared.infrastructure.json.Ts

@Serializable
data class ActivityEntryDocument(
    val id: Id,
    /** Journals before alert history hold only this. */
    val incidentId: Id? = null,
    val subjectType: SubjectType = SubjectType.INCIDENT,
    val subjectId: Id? = null,
    val at: Ts,
    val kind: ActivityKind,
    val actor: ActorDocument,
    val text: String,
    val data: Map<String, String> = emptyMap(),
)

fun ActivityEntry.toDocument() =
    ActivityEntryDocument(
        id = id,
        subjectType = subject.type,
        subjectId = subject.id,
        at = at,
        kind = kind,
        actor = actor.toDocument(),
        text = text,
        data = data,
    )

fun ActivityEntryDocument.toDomain() =
    ActivityEntry(
        id = id,
        subject =
            Subject(
                subjectType,
                checkNotNull(subjectId ?: incidentId) { "An activity entry has no subject" },
            ),
        at = at,
        kind = kind,
        actor = actor.toDomain(),
        text = text,
        data = data,
    )
