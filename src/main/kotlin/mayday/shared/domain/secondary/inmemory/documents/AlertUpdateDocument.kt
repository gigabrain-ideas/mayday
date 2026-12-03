package mayday.shared.domain.secondary.inmemory.documents

import kotlinx.serialization.Serializable
import mayday.alerting.domain.model.AlertUpdate
import mayday.shared.infrastructure.json.Ts

@Serializable
data class AlertUpdateDocument(
    val at: Ts,
    val actor: ActorDocument,
    val text: String,
)

fun AlertUpdate.toDocument() = AlertUpdateDocument(at = at, actor = actor.toDocument(), text = text)

fun AlertUpdateDocument.toDomain() = AlertUpdate(at = at, actor = actor.toDomain(), text = text)
