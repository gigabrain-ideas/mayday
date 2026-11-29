package mayday.agents.domain.model

import mayday.shared.domain.model.DomainException
import java.time.Duration

/**
 * The gateway refused the call with HTTP 429: the agent's budget or rate limit is used up.
 * Callers must not retry. [retryAfter] comes from the Retry-After header when the gateway sends one.
 */
class BudgetExhausted(val retryAfter: Duration?, detail: String = "") : DomainException(
    "resource_exhausted",
    "The AI gateway refused the call (HTTP 429): the agent budget or rate limit is used up." +
        (retryAfter?.let { " Retry after ${it.seconds} s." } ?: "") + (if (detail.isNotBlank()) " $detail" else ""),
)
