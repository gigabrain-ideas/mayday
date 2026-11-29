package mayday.adapters.security

import mayday.adapters.http.errorBody
import org.springframework.beans.factory.ObjectProvider
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.security.config.annotation.web.reactive.EnableWebFluxSecurity
import org.springframework.security.config.web.server.ServerHttpSecurity
import org.springframework.security.config.web.server.invoke
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder
import org.springframework.security.web.server.SecurityWebFilterChain
import org.springframework.security.web.server.ServerAuthenticationEntryPoint
import org.springframework.security.web.server.context.NoOpServerSecurityContextRepository
import org.springframework.security.web.server.savedrequest.NoOpServerRequestCache
import org.springframework.security.web.server.util.matcher.NegatedServerWebExchangeMatcher
import org.springframework.security.web.server.util.matcher.ServerWebExchangeMatchers.pathMatchers
import reactor.core.publisher.Mono

/**
 * Mayday is a stateless OAuth 2.0 resource server: each request carries a Keycloak access token
 * (`spring.security.oauth2.resourceserver.jwt.*`). [SignIn] turns the token into the Mayday principal; the API paths need one.
 * The domain decides what the principal may do.
 * gRPC-Web calls go to the gRPC server, which checks the token itself and answers with a gRPC status.
 */
@Configuration(proxyBeanMethods = false)
@EnableWebFluxSecurity
class SecurityConfiguration {
    @Bean
    fun securityWebFilterChain(http: ServerHttpSecurity, decoder: ObjectProvider<ReactiveJwtDecoder>, signIn: SignIn): SecurityWebFilterChain = http {
        securityMatcher(NegatedServerWebExchangeMatcher(pathMatchers("/mayday.v1.*/*")))
        csrf { disable() }
        httpBasic { disable() }
        formLogin { disable() }
        logout { disable() }
        headers { disable() }
        requestCache { requestCache = NoOpServerRequestCache.getInstance() }
        securityContextRepository = NoOpServerSecurityContextRepository.getInstance()
        authorizeExchange {
            authorize(pathMatchers("/api/**", "/scim/**", "/telemetry/**"), authenticated)
            authorize(pathMatchers(HttpMethod.POST, "/mcp"), authenticated)
            authorize(anyExchange, permitAll)
        }
        exceptionHandling { authenticationEntryPoint = unauthenticated() }
        if (decoder.ifAvailable != null) oauth2ResourceServer {
            jwt { jwtAuthenticationConverter = signIn }
            authenticationEntryPoint = unauthenticated()
        }
    }

    /** 401 with `WWW-Authenticate: Bearer` (RFC 6750) and the error body of every Mayday HTTP error. */
    private fun unauthenticated() = ServerAuthenticationEntryPoint { exchange, _ ->
        val response = exchange.response
        response.statusCode = HttpStatus.UNAUTHORIZED
        response.headers.set(HttpHeaders.WWW_AUTHENTICATE, "Bearer error=\"invalid_token\"")
        response.headers.contentType = MediaType.APPLICATION_JSON
        response.writeWith(Mono.just(response.bufferFactory().wrap(errorBody("unauthenticated", "Invalid token").toByteArray())))
    }
}
