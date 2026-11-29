package mayday.alerting.domain.model

import java.time.Instant
import mayday.shared.domain.model.Actor

data class AlertUpdate(val at: Instant, val actor: Actor, val text: String)
