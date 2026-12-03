package mayday.shared.infrastructure.json

import kotlinx.serialization.Serializable
import mayday.shared.domain.model.Actor
import mayday.shared.domain.model.ActorKind

@Serializable
data class ActorJson(
    val kind: ActorKind,
    val id: String,
    val name: String,
    val onBehalfOf: String? = null,
)

fun Actor.toJson() = ActorJson(kind = kind, id = id, name = name, onBehalfOf = onBehalfOf)

fun ActorJson.toDomain() = Actor(kind = kind, id = id, name = name, onBehalfOf = onBehalfOf)
