package mayday.shared.infrastructure.testcontainers

import org.springframework.test.context.ContextConfiguration

/** The Spring Boot test signs callers in with [Keycloak]: real access tokens, real token exchange. */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
@ContextConfiguration(initializers = [KeycloakInitializer::class])
annotation class KeycloakTest
