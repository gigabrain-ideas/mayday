package mayday

import mayday.identity.domain.model.GroupSyncSettings
import mayday.shared.domain.logic.SecretBox
import mayday.shared.domain.logic.TokenSigner
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

/** Domain values that the services get injected. The services themselves are @Service beans. */
@Configuration(proxyBeanMethods = false)
class DomainConfiguration {
    @Bean
    fun tokenSigner(settings: AppSettings) = TokenSigner(settings.signingKey().toByteArray())

    @Bean
    fun secretBox(settings: AppSettings) = SecretBox(settings.signingKey().toByteArray())

    @Bean
    fun groupSyncSettings(settings: AppSettings): GroupSyncSettings = settings.groups
}
