package mayday.agents.domain.model

import java.time.Instant

/** Nothing calls the paused resource before [until]. */
data class Pause(
    val until: Instant,
    val reason: String,
)
