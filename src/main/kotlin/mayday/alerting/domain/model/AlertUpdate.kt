package mayday.alerting.domain.model

import kotlinx.serialization.Serializable
import mayday.shared.domain.model.Actor
import mayday.shared.domain.model.Ts

@Serializable
data class AlertUpdate(val at: Ts, val actor: Actor, val text: String)
