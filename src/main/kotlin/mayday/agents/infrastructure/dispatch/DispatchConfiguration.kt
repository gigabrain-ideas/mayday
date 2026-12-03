package mayday.agents.infrastructure.dispatch

import mayday.shared.domain.secondary.Telemetry
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

@Configuration(proxyBeanMethods = false)
class DispatchConfiguration {
    @Bean
    fun agentDispatcher(telemetry: Telemetry) = WebhookDispatcher(telemetry = telemetry)
}
