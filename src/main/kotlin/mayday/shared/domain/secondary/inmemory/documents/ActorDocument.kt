package mayday.shared.domain.secondary.inmemory.documents

import kotlinx.serialization.Serializable
import mayday.shared.domain.model.Actor
import mayday.shared.domain.model.ActorKind
import mayday.shared.infrastructure.json.Id

@Serializable
data class ActorDocument(
    val kind: ActorKind,
    val id: String,
    val name: String,
    val onBehalfOf: Id? = null,
)

fun Actor.toDocument() = ActorDocument(kind = kind, id = ref, name = name, onBehalfOf = onBehalfOf)

fun ActorDocument.toDomain() = Actor.of(kind, id, name, onBehalfOf)
