package mayday

import mayday.agents.domain.model.AgentLinks
import mayday.agents.domain.model.LlmEnvironment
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

    @Bean
    fun llmEnvironment(settings: AppSettings): LlmEnvironment = settings.llm

    @Bean
    fun agentLinks(settings: AppSettings) =
        settings.publicUrl.trimEnd('/').let { AgentLinks(mayday = it, mcp = "$it/mcp", runbooks = "$it/runbooks/") }
}
