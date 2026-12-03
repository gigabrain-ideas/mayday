package mayday.shared.domain.secondary.inmemory.documents

import kotlinx.serialization.Serializable
import mayday.shared.domain.model.Actor
import mayday.shared.domain.model.ActorKind

@Serializable
data class ActorDocument(
    val kind: ActorKind,
    val id: String,
    val name: String,
    val onBehalfOf: String? = null,
)

fun Actor.toDocument() = ActorDocument(kind = kind, id = id, name = name, onBehalfOf = onBehalfOf)

fun ActorDocument.toDomain() = Actor(kind = kind, id = id, name = name, onBehalfOf = onBehalfOf)
