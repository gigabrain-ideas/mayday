package mayday.infrastructure.tokens

import mayday.AppSettings
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

@Configuration(proxyBeanMethods = false)
class TokenConfiguration {
    @Bean
    fun tokenSigner(settings: AppSettings) = TokenSigner(settings.signingKey().toByteArray())
}
