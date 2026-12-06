package mayday

import mayday.agents.domain.services.AGENT_RUN_EXECUTOR
import mayday.agents.domain.services.AGENT_TASK_EXECUTOR
import org.springframework.beans.factory.config.BeanPostProcessor
import org.springframework.core.task.SimpleAsyncTaskExecutor
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor
import java.util.concurrent.atomic.AtomicInteger

/**
 * Counts the background work of the agents: alert triggers, push deliveries and runs of the built-in agent.
 * A test that shows that something did not happen first waits with [awaitIdle] until that work is done.
 */
class BackgroundWork : BeanPostProcessor {
    private val inFlight = AtomicInteger()

    override fun postProcessBeforeInitialization(
        bean: Any,
        beanName: String,
    ): Any {
        val count = { task: Runnable ->
            inFlight.incrementAndGet()
            Runnable {
                try {
                    task.run()
                } finally {
                    inFlight.decrementAndGet()
                }
            }
        }
        when {
            beanName == AGENT_TASK_EXECUTOR && bean is SimpleAsyncTaskExecutor -> bean.setTaskDecorator(count)
            beanName == AGENT_RUN_EXECUTOR && bean is ThreadPoolTaskExecutor -> bean.setTaskDecorator(count)
        }
        return bean
    }

    /** Returns when no trigger, push or run is queued or running. */
    suspend fun awaitIdle(timeoutMs: Long = 10_000) =
        eventually(timeoutMs, "background work of the agents did not finish") {
            inFlight.get() ==
                0
        }
}
