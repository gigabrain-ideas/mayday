package mayday

import kotlinx.coroutines.runBlocking
import mayday.directory.ports.primary.Directory
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

@Configuration(proxyBeanMethods = false)
class DomainConfiguration {
    @Bean(destroyMethod = "stop")
    fun app(settings: AppSettings, ports: Ports, directory: Directory): App =
        App(settings, ports, directory).also { runBlocking { it.start() } }
}
