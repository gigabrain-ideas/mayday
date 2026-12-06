package mayday.shared.domain.model

open class DomainException(
    val code: String,
    message: String,
) : RuntimeException(message)

class NotFound(
    what: String,
    message: String = "$what not found",
) : DomainException("not_found", message)

class Forbidden(
    message: String = "You do not have permission for this action",
) : DomainException("forbidden", message)

class Invalid(
    message: String,
) : DomainException("invalid", message)

class Conflict(
    message: String,
) : DomainException("conflict", message)

class Unauthenticated(
    message: String = "Authentication required",
) : DomainException("unauthenticated", message)

class Unavailable(
    message: String,
) : DomainException("unavailable", message)

class ResourceExhausted(
    message: String,
) : DomainException("resource_exhausted", message)
