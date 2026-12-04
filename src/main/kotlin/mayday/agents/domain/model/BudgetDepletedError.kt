package mayday.agents.domain.model

import mayday.shared.domain.model.DomainException
import java.time.Instant

/** The budget of the LLM or of a tool is depleted. Nothing calls it again before [until]. */
class BudgetDepletedError(
    val until: Instant,
    reason: String,
) : DomainException("resource_exhausted", "$reason Wait until $until.")
