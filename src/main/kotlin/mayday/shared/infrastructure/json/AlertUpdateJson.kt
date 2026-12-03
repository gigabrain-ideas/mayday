package mayday.shared.infrastructure.json

import kotlinx.serialization.Serializable
import mayday.alerting.domain.model.AlertUpdate

@Serializable
data class AlertUpdateJson(
    val at: Ts,
    val actor: ActorJson,
    val text: String,
)

fun AlertUpdate.toJson() = AlertUpdateJson(at = at, actor = actor.toJson(), text = text)
