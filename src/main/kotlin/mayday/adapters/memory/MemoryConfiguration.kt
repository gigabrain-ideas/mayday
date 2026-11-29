package mayday.adapters.memory

import mayday.MaydayProperties
import mayday.Storage
import mayday.directory.ports.secondary.ProjectRepository
import mayday.directory.ports.secondary.TeamRepository
import mayday.policy.ports.secondary.ChangeRequestRepository
import mayday.policy.ports.secondary.SettingRepository
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

/** The memory storage adapter, on when MAYDAY_DATABASE_URL is not set. MAYDAY_DATA_DIR keeps a journal on disk. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnExpression("'\${mayday.database.url:}' == ''")
class MemoryConfiguration {
    @Bean(destroyMethod = "")
    fun memoryStore(props: MaydayProperties) = MemoryStore(props.journalDir)

    @Bean
    fun memoryStorage(store: MemoryStore) = Storage(store.ports())

    @Bean
    fun projectRepository(store: MemoryStore): ProjectRepository = store.projects

    @Bean
    fun teamRepository(store: MemoryStore): TeamRepository = store.teams

    @Bean
    fun settingRepository(store: MemoryStore): SettingRepository = store.settings

    @Bean
    fun changeRequestRepository(store: MemoryStore): ChangeRequestRepository = store.changeRequests
}
