package mayday.incidents.domain.model

import mayday.shared.domain.model.Actor
import java.time.Instant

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
    val updatedAt: Instant? = null,
) {
    companion object {
        /** The postmortem after a caller writes [input] over the [current] one. */
        fun written(
            input: PostmortemInput,
            current: Postmortem?,
            by: Actor,
            at: Instant,
        ) = Postmortem(
            status = input.status ?: current?.status ?: PostmortemStatus.DRAFT,
            summary = input.summary,
            impact = input.impact,
            rootCause = input.rootCause,
            detection = input.detection,
            resolution = input.resolution,
            lessons = input.lessons,
            actionItems =
                input.actionItems.map { item ->
                    val done = item.done ?: current?.actionItems.orEmpty().any { it.text == item.text && it.done }
                    ActionItem(item.text, item.owner, done)
                },
            updatedBy = by,
            updatedAt = at,
        )
    }
}
