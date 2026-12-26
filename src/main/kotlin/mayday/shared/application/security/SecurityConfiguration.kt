package mayday.shared.application.security

import mayday.organization.application.security.SignIn
import mayday.organization.domain.model.OrgRole
import mayday.shared.application.http.errorBody
import org.springframework.beans.factory.ObjectProvider
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.security.access.hierarchicalroles.RoleHierarchy
import org.springframework.security.access.hierarchicalroles.RoleHierarchyImpl
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity
import org.springframework.security.config.annotation.web.invoke
import org.springframework.security.config.http.SessionCreationPolicy
import org.springframework.security.oauth2.jwt.JwtDecoder
import org.springframework.security.web.AuthenticationEntryPoint
import org.springframework.security.web.SecurityFilterChain
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter.ReferrerPolicy
import org.springframework.security.web.savedrequest.NullRequestCache

/**
 * Mayday is a stateless OAuth 2.0 resource server: each request carries a Keycloak access token
 * (`spring.security.oauth2.resourceserver.jwt.*`). [SignIn] turns the token into the Mayday principal; the API paths need one.
 * The domain decides what the principal may do. gRPC calls go to the gRPC port, where the caller interceptor checks the token.
 * The front-end serves the web interface and its page headers; Mayday serves only APIs.
 */
@Configuration(proxyBeanMethods = false)
@EnableWebSecurity
@EnableMethodSecurity
class SecurityConfiguration {
    @Bean
    fun securityFilterChain(
        http: HttpSecurity,
        decoder: ObjectProvider<JwtDecoder>,
        signIn: SignIn,
    ): SecurityFilterChain {
        http {
            csrf { disable() }
            httpBasic { disable() }
            formLogin { disable() }
            logout { disable() }
            headers {
                defaultsDisabled = true
                contentTypeOptions { }
                referrerPolicy { policy = ReferrerPolicy.SAME_ORIGIN }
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
            if (decoder.ifAvailable != null) {
                oauth2ResourceServer {
                    jwt { jwtAuthenticationConverter = signIn }
                    authenticationEntryPoint = unauthenticated()
                }
            }
        }
        return http.build()
    }

    /** Organization roles: an administrator has every right of a member, a member every right of a viewer. */
    @Bean
    fun roleHierarchy(): RoleHierarchy =
        RoleHierarchyImpl.fromHierarchy(OrgRole.entries.sortedByDescending { it.rank }.joinToString(" > ") { it.authority })

    /** 401 with `WWW-Authenticate: Bearer` (RFC 6750) and the error body of every Mayday HTTP error. */
    private fun unauthenticated() =
        AuthenticationEntryPoint { _, response, _ ->
            response.status = HttpStatus.UNAUTHORIZED.value()
            response.setHeader(HttpHeaders.WWW_AUTHENTICATE, "Bearer error=\"invalid_token\"")
            response.contentType = MediaType.APPLICATION_JSON_VALUE
            response.writer.write(errorBody("unauthenticated", "Invalid token"))
        }
}
