package mayday.shared.infrastructure.credentials

/** The gateway answered with an error that is not a budget refusal. [status] is the HTTP status, 0 for a network error. */
class GatewayError(
    val status: Int,
    message: String,
) : RuntimeException(message)
