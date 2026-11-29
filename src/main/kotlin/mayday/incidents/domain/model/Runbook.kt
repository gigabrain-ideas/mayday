package mayday.incidents.domain.model

import java.time.Instant
import mayday.shared.domain.model.Actor

data class Runbook(
    val title: String,
    val body: String,
    val generatedBy: Actor,
    val createdAt: Instant,
)
