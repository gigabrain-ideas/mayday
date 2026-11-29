package mayday.adapters.security

import mayday.adapters.http.WebFilters
import mayday.adapters.http.errorBody
import org.springframework.beans.factory.ObjectProvider
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity
import org.springframework.security.config.annotation.web.invoke
import org.springframework.security.config.http.SessionCreationPolicy
import org.springframework.security.oauth2.jwt.JwtDecoder
import org.springframework.boot.security.oauth2.server.resource.autoconfigure.OAuth2ResourceServerProperties
import org.springframework.security.web.AuthenticationEntryPoint
import org.springframework.security.web.header.Header
import org.springframework.security.web.header.writers.DelegatingRequestMatcherHeaderWriter
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter.ReferrerPolicy
import org.springframework.security.web.header.writers.StaticHeadersWriter
import org.springframework.security.web.util.matcher.NegatedRequestMatcher
import org.springframework.security.web.util.matcher.RequestMatcher
import java.net.URI
import org.springframework.security.web.SecurityFilterChain
import org.springframework.security.web.savedrequest.NullRequestCache

/**
 * Mayday is a stateless OAuth 2.0 resource server: each request carries a Keycloak access token
 * (`spring.security.oauth2.resourceserver.jwt.*`). [SignIn] turns the token into the Mayday principal; the API paths need one.
 * The domain decides what the principal may do. gRPC calls go to the gRPC port, where the caller interceptor checks the token.
 */
@Configuration(proxyBeanMethods = false)
@EnableWebSecurity
class SecurityConfiguration {
    @Bean
    fun securityFilterChain(http: HttpSecurity, decoder: ObjectProvider<JwtDecoder>, signIn: SignIn, jwt: OAuth2ResourceServerProperties): SecurityFilterChain {
        http {
            csrf { disable() }
            httpBasic { disable() }
            formLogin { disable() }
            logout { disable() }
            headers {
                defaultsDisabled = true
                contentTypeOptions { }
                referrerPolicy { policy = ReferrerPolicy.SAME_ORIGIN }
                addHeaderWriter(DelegatingRequestMatcherHeaderWriter(NegatedRequestMatcher(API), pageHeaders(jwt)))
            }
            requestCache { requestCache = NullRequestCache() }
            sessionManagement { sessionCreationPolicy = SessionCreationPolicy.STATELESS }
            authorizeHttpRequests {
                authorize("/api/**", authenticated)
                authorize("/scim/**", authenticated)
                authorize("/telemetry/**", authenticated)
                authorize(HttpMethod.POST, "/mcp", authenticated)
                authorize(anyRequest, permitAll)
            }
            exceptionHandling { authenticationEntryPoint = unauthenticated() }
            if (decoder.ifAvailable != null) oauth2ResourceServer {
                jwt { jwtAuthenticationConverter = signIn }
                authenticationEntryPoint = unauthenticated()
            }
        }
        return http.build()
    }

    /** The web interface may call the token endpoint of the issuer for sign-in and renewal. */
    private fun pageHeaders(jwt: OAuth2ResourceServerProperties): StaticHeadersWriter {
        val issuer = jwt.jwt.issuerUri?.let { URI.create(it).resolve("/").toString().trimEnd('/') }.orEmpty()
        return StaticHeadersWriter(listOf(
            Header("Content-Security-Policy", "default-src 'self'; img-src 'self' data: blob:; style-src 'self' 'unsafe-inline'; connect-src 'self' $issuer; frame-ancestors 'none'; base-uri 'none'; form-action 'self'"),
            Header("X-Frame-Options", "DENY"),
        ))
    }

    /** 401 with `WWW-Authenticate: Bearer` (RFC 6750) and the error body of every Mayday HTTP error. */
    private fun unauthenticated() = AuthenticationEntryPoint { _, response, _ ->
        response.status = HttpStatus.UNAUTHORIZED.value()
        response.setHeader(HttpHeaders.WWW_AUTHENTICATE, "Bearer error=\"invalid_token\"")
        response.contentType = MediaType.APPLICATION_JSON_VALUE
        response.writer.write(errorBody("unauthenticated", "Invalid token"))
    }

    private companion object {
        val API = RequestMatcher { r -> WebFilters.API_PATHS.any { r.requestURI.removePrefix(r.contextPath).startsWith(it) } }
    }
}
