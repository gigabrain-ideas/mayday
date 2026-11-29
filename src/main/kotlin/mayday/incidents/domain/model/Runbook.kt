package mayday.incidents.domain.model

import kotlinx.serialization.Serializable
import mayday.shared.domain.model.Actor
import mayday.shared.domain.model.Ts

@Serializable
data class Runbook(
    val title: String,
    val body: String,
    val generatedBy: Actor,
    val createdAt: Ts,
)
