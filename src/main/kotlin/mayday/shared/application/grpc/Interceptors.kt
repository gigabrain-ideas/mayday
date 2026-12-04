package mayday.shared.application.grpc

import io.grpc.Metadata
import io.grpc.ServerCall
import io.grpc.ServerCallHandler
import io.grpc.ServerInterceptor
import io.grpc.Status
import io.grpc.StatusException
import kotlinx.serialization.SerializationException
import mayday.organization.application.security.SignIn
import mayday.organization.domain.services.CallerToken
import mayday.shared.domain.model.DomainException
import mayday.shared.domain.model.Forbidden
import mayday.shared.domain.model.Invalid
import mayday.shared.domain.model.Unauthenticated
import org.springframework.beans.factory.ObjectProvider
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.Ordered
import org.springframework.core.annotation.Order
import org.springframework.grpc.server.GlobalServerInterceptor
import org.springframework.grpc.server.exception.GrpcExceptionHandler
import org.springframework.grpc.server.security.AuthenticationProcessInterceptor
import org.springframework.grpc.server.security.GrpcSecurity
import org.springframework.security.access.AccessDeniedException
import org.springframework.security.core.AuthenticationException
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.oauth2.jwt.JwtDecoder
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException
import org.springframework.stereotype.Component
import java.util.logging.Level
import java.util.logging.Logger

object Grpc {
    val AUTHORIZATION: Metadata.Key<String> = Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER)
    val ERROR_CODE: Metadata.Key<String> = Metadata.Key.of("mayday-error-code", Metadata.ASCII_STRING_MARSHALLER)

    fun status(code: String): Status =
        when (code) {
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
 * The gRPC port is an OAuth 2.0 resource server through Spring gRPC security. A call with a bearer token signs in through [SignIn],
 * as on HTTP; a refused token ends the call. Every call passes on to method security, so calls such as GetAuthConfig work without a token.
 * Spring gRPC puts the security context in the coroutine of the call.
 */
@Configuration(proxyBeanMethods = false)
class GrpcSecurityConfiguration {
    @Bean
    @GlobalServerInterceptor
    fun grpcAuthentication(
        grpc: GrpcSecurity,
        decoder: ObjectProvider<JwtDecoder>,
        signIn: SignIn,
    ): AuthenticationProcessInterceptor {
        grpc.authorizeRequests { it.allRequests().permitAll() }
        if (decoder.ifAvailable != null) grpc.oauth2ResourceServer { it.jwt { jwt -> jwt.jwtAuthenticationConverter(signIn) } }
        return grpc.build()
    }
}

/** Gives the audit record of the call the caller that Spring Security signed in. */
@Component
@GlobalServerInterceptor
@Order(GrpcSecurity.CONTEXT_FILTER_ORDER)
class AuditCallerInterceptor : ServerInterceptor {
    override fun <Q, R> interceptCall(
        call: ServerCall<Q, R>,
        headers: Metadata,
        next: ServerCallHandler<Q, R>,
    ): ServerCall.Listener<Q> {
        (SecurityContextHolder.getContext().authentication as? CallerToken)?.let { AuditHeaders.CONTEXT.get()?.caller = it.audit() }
        return next.startCall(call, headers)
    }
}

/**
 * Maps errors to gRPC status codes. The domain code (for example "locked") is in the trailer mayday-error-code, and the status keeps the
 * domain error as its cause for the audit record. Other errors become INTERNAL with a generic message; the details go to the log only.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
class DomainErrorHandler : GrpcExceptionHandler {
    private val log = Logger.getLogger("mayday.grpc")

    override fun handleException(exception: Throwable): StatusException {
        val domain =
            when (exception) {
                is DomainException -> exception
                is SerializationException -> Invalid(exception.message ?: "Invalid request")
                is InvalidBearerTokenException -> Unauthenticated("Invalid token")
                is AuthenticationException -> Unauthenticated()
                is AccessDeniedException -> Forbidden()
                else -> null
            }
        if (domain == null) {
            log.log(Level.SEVERE, "gRPC call failed", exception)
            return Status.INTERNAL.withDescription("Something went wrong. The error is logged.").asException()
        }
        val trailers = Metadata().apply { put(Grpc.ERROR_CODE, domain.code) }
        return Grpc
            .status(domain.code)
            .withDescription(domain.message)
            .withCause(domain)
            .asException(trailers)
    }
}
