package mayday.shared.domain.secondary.inmemory.documents

import kotlinx.serialization.Serializable
import mayday.incidents.domain.model.Postmortem
import mayday.incidents.domain.model.PostmortemStatus
import mayday.shared.infrastructure.json.Ts

@Serializable
data class PostmortemDocument(
    val status: PostmortemStatus = PostmortemStatus.DRAFT,
    val summary: String = "",
    val impact: String = "",
    val rootCause: String = "",
    val detection: String = "",
    val resolution: String = "",
    val lessons: String = "",
    val actionItems: List<ActionItemDocument> = emptyList(),
    val updatedBy: ActorDocument? = null,
    val updatedAt: Ts? = null,
)

fun Postmortem.toDocument() =
    PostmortemDocument(
        status = status,
        summary = summary,
        impact = impact,
        rootCause = rootCause,
        detection = detection,
        resolution = resolution,
        lessons = lessons,
        actionItems = actionItems.map { it.toDocument() },
        updatedBy = updatedBy?.toDocument(),
        updatedAt = updatedAt,
    )

fun PostmortemDocument.toDomain() =
    Postmortem(
        status = status,
        summary = summary,
        impact = impact,
        rootCause = rootCause,
        detection = detection,
        resolution = resolution,
        lessons = lessons,
        actionItems = actionItems.map { it.toDomain() },
        updatedBy = updatedBy?.toDomain(),
        updatedAt = updatedAt,
    )
