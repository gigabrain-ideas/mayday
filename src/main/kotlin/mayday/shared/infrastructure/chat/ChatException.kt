package mayday.shared.infrastructure.chat

/** The chat [product] refused a call or did not answer it. [code] is its error code, for example `users_not_found`. */
open class ChatException(
    val product: String,
    val method: String,
    val code: String,
    cause: Throwable? = null,
) : RuntimeException("$product $method failed: $code", cause)
