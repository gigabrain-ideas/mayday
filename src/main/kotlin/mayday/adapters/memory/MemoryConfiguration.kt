package mayday.adapters.memory

import mayday.MaydayProperties
import mayday.Ports
import mayday.Storage
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

/** The memory storage adapter, on when MAYDAY_DATABASE_URL is not set. MAYDAY_DATA_DIR keeps a journal on disk. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnExpression("'\${mayday.database.url:}' == ''")
class MemoryConfiguration {
    @Bean
    fun memoryStorage(props: MaydayProperties) = Storage(MemoryStore(props.journalDir).ports())
}
