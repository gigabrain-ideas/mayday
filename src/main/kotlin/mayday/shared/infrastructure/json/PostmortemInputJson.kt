package mayday.shared.infrastructure.json

import kotlinx.serialization.Serializable
import mayday.incidents.domain.model.PostmortemInput
import mayday.incidents.domain.model.PostmortemStatus

@Serializable
data class PostmortemInputJson(
    val status: PostmortemStatus? = null,
    val summary: String = "",
    val impact: String = "",
    val rootCause: String = "",
    val detection: String = "",
    val resolution: String = "",
    val lessons: String = "",
    val actionItems: List<ActionItemJson> = emptyList(),
)

fun PostmortemInputJson.toDomain() =
    PostmortemInput(
        status = status,
        summary = summary,
        impact = impact,
        rootCause = rootCause,
        detection = detection,
        resolution = resolution,
        lessons = lessons,
        actionItems = actionItems.map { it.toDomain() },
    )
