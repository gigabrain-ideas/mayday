package mayday.shared.infrastructure.testcontainers

import org.springframework.boot.test.util.TestPropertyValues
import org.springframework.context.ApplicationContextInitializer
import org.springframework.context.ConfigurableApplicationContext

/** Points the resource server and the token exchange client registration of the application at [Keycloak]. */
class KeycloakInitializer : ApplicationContextInitializer<ConfigurableApplicationContext> {
    override fun initialize(context: ConfigurableApplicationContext) {
        TestPropertyValues
            .of(
                "spring.security.oauth2.resourceserver.jwt.issuer-uri=${Keycloak.issuer}",
                "spring.security.oauth2.client.registration.keycloak.provider=keycloak",
                "spring.security.oauth2.client.registration.keycloak.client-id=${Keycloak.CLIENT}",
                "spring.security.oauth2.client.registration.keycloak.client-secret=${Keycloak.CLIENT_SECRET}",
                "spring.security.oauth2.client.registration.keycloak.authorization-grant-type=urn:ietf:params:oauth:grant-type:token-exchange",
                "spring.security.oauth2.client.provider.keycloak.token-uri=${Keycloak.tokenUri}",
            ).applyTo(context.environment)
    }
}
