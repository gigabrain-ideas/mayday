package mayday.shared.domain.secondary.inmemory.documents

import kotlinx.serialization.Serializable
import mayday.oncall.domain.model.EscalationPage
import mayday.shared.infrastructure.json.Id
import mayday.shared.infrastructure.json.Ts

@Serializable
data class EscalationPageDocument(
    val at: Ts,
    val level: Int,
    val cycle: Int,
    val userIds: List<Id> = emptyList(),
    val manual: Boolean = false,
    val failed: Boolean = false,
)

fun EscalationPage.toDocument() =
    EscalationPageDocument(
        at = at,
        level = level,
        cycle = cycle,
        userIds = userIds,
        manual = manual,
        failed = failed,
    )

fun EscalationPageDocument.toDomain() =
    EscalationPage(
        at = at,
        level = level,
        cycle = cycle,
        userIds = userIds,
        manual = manual,
        failed = failed,
    )
