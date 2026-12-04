package mayday.shared.infrastructure.scheduling

import mayday.MaydayProperties
import mayday.agents.domain.services.AGENT_RUN_EXECUTOR
import mayday.agents.domain.services.AGENT_TASK_EXECUTOR
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.task.SimpleAsyncTaskExecutor
import org.springframework.scheduling.annotation.EnableScheduling
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor

/** The executors of the agent runs, and the scheduled jobs. */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
class SchedulingConfiguration {
    @Bean(AGENT_RUN_EXECUTOR)
    fun agentRunExecutor(props: MaydayProperties) =
        ThreadPoolTaskExecutor().apply {
            corePoolSize = props.agentConcurrency
            maxPoolSize = props.agentConcurrency
            setThreadNamePrefix("agent-run-")
        }

    @Bean(AGENT_TASK_EXECUTOR)
    fun agentTaskExecutor() = SimpleAsyncTaskExecutor("agent-task-").apply { setVirtualThreads(true) }
}
