package mayday.incidents.domain.model

import kotlinx.serialization.Serializable
import mayday.shared.domain.model.Actor
import mayday.shared.domain.model.Ts

@Serializable
data class Postmortem(
    val status: PostmortemStatus = PostmortemStatus.DRAFT,
    val summary: String = "",
    val impact: String = "",
    val rootCause: String = "",
    val detection: String = "",
    val resolution: String = "",
    val lessons: String = "",
    val actionItems: List<ActionItem> = emptyList(),
    val updatedBy: Actor? = null,
    val updatedAt: Ts? = null,
)
