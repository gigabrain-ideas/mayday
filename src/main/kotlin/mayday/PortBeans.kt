package mayday

import mayday.directory.ports.secondary.ProjectRepository
import mayday.directory.ports.secondary.TeamRepository
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import java.time.Clock

/** The secondary ports of the storage adapter as beans. Domain services get them by injection. */
@Configuration(proxyBeanMethods = false)
class PortBeans {
    @Bean fun clock(ports: Ports): Clock = ports.clock
    @Bean fun projectRepository(ports: Ports): ProjectRepository = ports.projects
    @Bean fun teamRepository(ports: Ports): TeamRepository = ports.teams
}
