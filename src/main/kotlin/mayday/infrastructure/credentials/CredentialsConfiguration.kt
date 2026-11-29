package mayday.infrastructure.credentials

import mayday.shared.ports.secondary.Telemetry
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

@Configuration(proxyBeanMethods = false)
class CredentialsConfiguration {
    @Bean
    fun credentials(telemetry: Telemetry) = Credentials(telemetry = telemetry)
}
