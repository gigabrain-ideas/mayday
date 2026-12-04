package mayday

import mayday.organization.domain.model.GroupSyncSettings
import mayday.shared.domain.services.SecretBox
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

/** Domain values that the services get injected. The services themselves are @Service beans. */
@Configuration(proxyBeanMethods = false)
class DomainConfiguration {
    @Bean
    fun secretBox(settings: AppSettings) = SecretBox(settings.signingKey().toByteArray())

    @Bean
    fun groupSyncSettings(settings: AppSettings): GroupSyncSettings = settings.groups
}
