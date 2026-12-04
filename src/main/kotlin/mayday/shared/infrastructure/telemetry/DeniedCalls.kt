package mayday.shared.infrastructure.telemetry

import io.opentelemetry.api.OpenTelemetry
import io.opentelemetry.api.common.AttributeKey
import io.opentelemetry.api.trace.StatusCode
import mayday.VERSION
import org.aopalliance.intercept.MethodInvocation
import org.springframework.context.ApplicationEventPublisher
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.context.event.EventListener
import org.springframework.security.authorization.AuthorizationEventPublisher
import org.springframework.security.authorization.SpringAuthorizationEventPublisher
import org.springframework.security.authorization.event.AuthorizationDeniedEvent

/**
 * Method security refuses a use case before its own span starts. Each refusal becomes the span `authorization.denied`
 * in the trace of the request, with the use case in `code.function.name` and `error.type` `forbidden` or `unauthenticated`.
 */
@Configuration(proxyBeanMethods = false)
class DeniedCalls(
    openTelemetry: OpenTelemetry,
) {
    private val tracer = openTelemetry.getTracer("mayday", VERSION)

    @Bean
    fun authorizationEventPublisher(events: ApplicationEventPublisher): AuthorizationEventPublisher =
        SpringAuthorizationEventPublisher(events)

    @EventListener
    fun denied(event: AuthorizationDeniedEvent<*>) {
        val call = event.source as? MethodInvocation ?: return
        val type = if (event.authentication.get()?.isAuthenticated == true) "forbidden" else "unauthenticated"
        tracer.spanBuilder("authorization.denied").startSpan().apply {
            setAttribute(FUNCTION, "${call.method.declaringClass.simpleName}.${call.method.name}")
            setAttribute(ERROR_TYPE, type)
            setStatus(StatusCode.ERROR, type)
            end()
        }
    }

    private companion object {
        val FUNCTION: AttributeKey<String> = AttributeKey.stringKey("code.function.name")
        val ERROR_TYPE: AttributeKey<String> = AttributeKey.stringKey("error.type")
    }
}
