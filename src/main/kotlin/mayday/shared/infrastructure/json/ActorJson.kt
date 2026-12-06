package mayday.shared.infrastructure.json

import kotlinx.serialization.Serializable
import mayday.shared.domain.model.Actor
import mayday.shared.domain.model.ActorKind

@Serializable
data class ActorJson(
    val kind: ActorKind,
    val id: String,
    val name: String,
    val onBehalfOf: OptionalId = null,
)

fun Actor.toJson() = ActorJson(kind = kind, id = ref, name = name, onBehalfOf = onBehalfOf)

fun ActorJson.toDomain() = Actor.of(kind, id, name, onBehalfOf)
