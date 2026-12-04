package mayday.shared.infrastructure.credentials

import mayday.shared.domain.secondary.Telemetry
import mayday.shared.infrastructure.oauth.OAuthTokens
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

@Configuration(proxyBeanMethods = false)
class CredentialsConfiguration {
    @Bean
    fun oauthTokens() = OAuthTokens()

    @Bean
    fun credentials(
        tokens: OAuthTokens,
        telemetry: Telemetry,
    ) = Credentials(tokens = tokens, telemetry = telemetry)
}
