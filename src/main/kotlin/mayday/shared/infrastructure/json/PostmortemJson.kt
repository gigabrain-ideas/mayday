package mayday.shared.infrastructure.json

import kotlinx.serialization.Serializable
import mayday.incidents.domain.model.Postmortem
import mayday.incidents.domain.model.PostmortemStatus

@Serializable
data class PostmortemJson(
    val status: PostmortemStatus = PostmortemStatus.DRAFT,
    val summary: String = "",
    val impact: String = "",
    val rootCause: String = "",
    val detection: String = "",
    val resolution: String = "",
    val lessons: String = "",
    val actionItems: List<ActionItemJson> = emptyList(),
    val updatedBy: ActorJson? = null,
    val updatedAt: Ts? = null,
)

fun Postmortem.toJson() =
    PostmortemJson(
        status = status,
        summary = summary,
        impact = impact,
        rootCause = rootCause,
        detection = detection,
        resolution = resolution,
        lessons = lessons,
        actionItems = actionItems.map { it.toJson() },
        updatedBy = updatedBy?.toJson(),
        updatedAt = updatedAt,
    )

fun PostmortemJson.toDomain() =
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
