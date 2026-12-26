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
                    ActionItem(item.text, item.owner, item.done ?: (currentOf(item, input, current)?.done == true))
                },
            updatedBy = by,
            updatedAt = at,
        )

        /** The current item with the same text and owner. When only the owner changed, the text finds it if no other item has that text. */
        private fun currentOf(
            item: ActionItemInput,
            input: PostmortemInput,
            current: Postmortem?,
        ): ActionItem? {
            val sameText = current?.actionItems.orEmpty().filter { it.text == item.text }
            return sameText.firstOrNull { it.owner == item.owner }
                ?: sameText.singleOrNull()?.takeIf { input.actionItems.count { other -> other.text == item.text } == 1 }
        }
    }
}
