package mayday.shared.application.grpc

import io.grpc.ForwardingServerCall
import io.grpc.Metadata
import io.grpc.ServerCall
import io.grpc.ServerCallHandler
import io.grpc.ServerInterceptor
import io.grpc.Status
import io.grpc.kotlin.CoroutineContextServerInterceptor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import mayday.audit.domain.model.AuditActor
import mayday.identity.application.security.SignIn
import mayday.identity.domain.services.CallerContext
import mayday.identity.domain.services.CallerToken
import mayday.identity.domain.services.FailedSignIn
import mayday.shared.domain.model.DomainException
import mayday.shared.domain.model.Invalid
import mayday.shared.domain.model.Unauthenticated
import org.springframework.beans.factory.ObjectProvider
import org.springframework.core.Ordered
import org.springframework.core.annotation.Order
import org.springframework.grpc.server.GlobalServerInterceptor
import org.springframework.security.core.AuthenticationException
import org.springframework.security.oauth2.jwt.JwtDecoder
import org.springframework.security.oauth2.jwt.JwtException
import org.springframework.stereotype.Component
import java.util.logging.Level
import java.util.logging.Logger
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext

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

/**
 * Signs in the caller of each call that carries a bearer token and puts it in the Spring Security context of the call's coroutine,
 * where method security and the domain read it. A refused token stays in the context, so services that need a caller report why.
 */
@Component
@GlobalServerInterceptor
@Order(Ordered.HIGHEST_PRECEDENCE + 22)
class CallerInterceptor(private val signIn: SignIn, private val decoder: ObjectProvider<JwtDecoder>) : CoroutineContextServerInterceptor() {
    override fun coroutineContext(call: ServerCall<*, *>, headers: Metadata): CoroutineContext {
        val authorization = headers.get(Grpc.AUTHORIZATION) ?: return EmptyCoroutineContext
        val audit = AuditHeaders.CONTEXT.get()
        audit?.caller = AuditActor.anonymous.copy(credential = "access_token")
        return try {
            val token = runBlocking { authenticate(authorization) }
            audit?.caller = token.audit()
            CallerContext(token)
        } catch (e: DomainException) {
            CallerContext(FailedSignIn(e))
        }
    }

    private suspend fun authenticate(authorization: String): CallerToken {
        val token = authorization.takeIf { it.startsWith("Bearer ", ignoreCase = true) }?.substring(7)?.trim() ?: throw Unauthenticated()
        val jwt = try {
            val d = decoder.ifAvailable ?: throw Unauthenticated("Sign-in is not configured")
            withContext(Dispatchers.IO) { d.decode(token) }
        } catch (e: JwtException) {
            throw Unauthenticated("Invalid token")
        }
        return signIn.of(jwt)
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
            is AuthenticationException -> Unauthenticated()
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
