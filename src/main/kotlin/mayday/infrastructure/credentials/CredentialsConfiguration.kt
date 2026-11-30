package mayday.infrastructure.credentials

import mayday.infrastructure.oauth.OAuthTokens
import mayday.shared.ports.secondary.Telemetry
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

@Configuration(proxyBeanMethods = false)
class CredentialsConfiguration {
    @Bean
    fun oauthTokens() = OAuthTokens()

    @Bean
    fun credentials(tokens: OAuthTokens, telemetry: Telemetry) = Credentials(tokens = tokens, telemetry = telemetry)
}
