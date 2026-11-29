package mayday.infrastructure.postgres

import kotlinx.serialization.Serializable
import mayday.infrastructure.json.Ts
import mayday.shared.domain.model.DomainEvent

@Serializable
data class DomainEventMessage(
    val type: String,
    val subjectId: String,
    val at: Ts,
    val teamIds: List<String> = emptyList(),
    val data: Map<String, String> = emptyMap(),
    val item: Map<String, String> = emptyMap(),
    val traceparent: String = "",
)

fun DomainEvent.toMessage() = DomainEventMessage(
    type = type, subjectId = subjectId, at = at, teamIds = teamIds, data = data, item = item, traceparent = traceparent,
)

fun DomainEventMessage.toDomain() = DomainEvent(
    type = type, subjectId = subjectId, at = at, teamIds = teamIds, data = data, item = item, traceparent = traceparent,
)
