package mayday.shared.application.grpc

import io.grpc.ForwardingServerCall
import io.grpc.Metadata
import io.grpc.ServerCall
import io.grpc.ServerCallHandler
import io.grpc.ServerInterceptor
import io.grpc.Status
import io.grpc.kotlin.CoroutineContextServerInterceptor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import mayday.audit.domain.model.AuditActor
import mayday.audit.domain.model.auditContext
import mayday.identity.application.security.SignIn
import mayday.identity.domain.model.Principal
import mayday.shared.domain.model.DomainException
import mayday.shared.domain.model.Invalid
import mayday.shared.domain.model.Unauthenticated
import org.springframework.beans.factory.ObjectProvider
import org.springframework.core.Ordered
import org.springframework.core.annotation.Order
import org.springframework.grpc.server.GlobalServerInterceptor
import org.springframework.security.oauth2.jwt.JwtDecoder
import org.springframework.security.oauth2.jwt.JwtException
import org.springframework.stereotype.Component
import java.util.logging.Level
import java.util.logging.Logger
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

object Grpc {
    val AUTHORIZATION: Metadata.Key<String> = Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER)
    val ERROR_CODE: Metadata.Key<String> = Metadata.Key.of("mayday-error-code", Metadata.ASCII_STRING_MARSHALLER)

    fun status(code: String): Status = when (code) {
        "not_found" -> Status.NOT_FOUND
        "forbidden" -> Status.PERMISSION_DENIED
        "locked" -> Status.FAILED_PRECONDITION
        "invalid" -> Status.INVALID_ARGUMENT
        "conflict" -> Status.ABORTED
        "unauthenticated" -> Status.UNAUTHENTICATED
        "unavailable" -> Status.UNAVAILABLE
        "resource_exhausted" -> Status.RESOURCE_EXHAUSTED
        else -> Status.INVALID_ARGUMENT
    }
}

/** The caller of the current gRPC call. A service asks for it, so calls without credentials stay possible. */
class Caller(private val signIn: suspend () -> Principal) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<Caller>

    suspend operator fun invoke(): Principal = signIn()
}

suspend fun caller(): Principal = currentCoroutineContext()[Caller]?.invoke() ?: throw Unauthenticated()

/** Gives each call a [Caller] that verifies the bearer token of the call and signs its caller in. */
@Component
@GlobalServerInterceptor
@Order(Ordered.HIGHEST_PRECEDENCE + 22)
class CallerInterceptor(private val signIn: SignIn, private val decoder: ObjectProvider<JwtDecoder>) : CoroutineContextServerInterceptor() {
    override fun coroutineContext(call: ServerCall<*, *>, headers: Metadata): CoroutineContext {
        val authorization = headers.get(Grpc.AUTHORIZATION)
        return Caller { authenticate(authorization) }
    }

    private suspend fun authenticate(authorization: String?): Principal {
        val audit = auditContext()
        audit?.caller = AuditActor.anonymous.copy(credential = "access_token")
        val token = authorization?.takeIf { it.startsWith("Bearer ", ignoreCase = true) }?.substring(7)?.trim() ?: throw Unauthenticated()
        val jwt = try {
            val d = decoder.ifAvailable ?: throw Unauthenticated("Sign-in is not configured")
            withContext(Dispatchers.IO) { d.decode(token) }
        } catch (e: JwtException) {
            throw Unauthenticated("Invalid token")
        }
        return signIn.of(jwt).also { audit?.caller = it.audit() }.principal
    }
}

/**
 * Maps domain errors to gRPC status codes. The domain code (for example "locked") is in the trailer mayday-error-code.
 * Other errors become INTERNAL with a generic message; the details go to the log only.
 */
@Component
@GlobalServerInterceptor
@Order(Ordered.HIGHEST_PRECEDENCE)
class ErrorInterceptor : ServerInterceptor {
    private val log = Logger.getLogger("mayday.grpc")

    override fun <Q, R> interceptCall(call: ServerCall<Q, R>, headers: Metadata, next: ServerCallHandler<Q, R>): ServerCall.Listener<Q> =
        next.startCall(object : ForwardingServerCall.SimpleForwardingServerCall<Q, R>(call) {
            override fun close(status: Status, trailers: Metadata) = super.close(translate(call, status, trailers), trailers)
        }, headers)

    private fun translate(call: ServerCall<*, *>, status: Status, trailers: Metadata): Status {
        if (status.isOk) return status
        val domain = when (val cause = status.cause) {
            is DomainException -> cause
            is SerializationException -> Invalid(cause.message ?: "Invalid request")
            else -> null
        }
        if (domain != null) {
            trailers.put(Grpc.ERROR_CODE, domain.code)
            return Grpc.status(domain.code).withDescription(domain.message)
        }
        if (status.code == Status.Code.UNKNOWN) {
            log.log(Level.SEVERE, "${call.methodDescriptor.fullMethodName} failed", status.cause)
            return Status.INTERNAL.withDescription("Something went wrong. The error is logged.")
        }
        return status
    }
}
