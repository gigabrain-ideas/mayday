package mayday.alerting

import mayday.shared.domain.model.CriticalWork
import org.springframework.beans.factory.config.BeanPostProcessor
import org.springframework.boot.test.context.TestComponent
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.coroutines.coroutineContext
import mayday.alerting.domain.model.Alert
import mayday.alerting.ports.secondary.AlertRepository

/** Records for each alert save whether it runs as critical work. It wraps the alert store. */
@TestComponent
class CriticalWorkProbe : BeanPostProcessor {
    val critical = CopyOnWriteArrayList<Boolean>()

    override fun postProcessAfterInitialization(bean: Any, beanName: String): Any =
        if (beanName != "alertRepository" || bean !is AlertRepository) bean
        else object : AlertRepository by bean {
            override suspend fun save(alert: Alert, expectedVersion: Long?) {
                critical += coroutineContext[CriticalWork.Key] != null
                bean.save(alert, expectedVersion)
            }
        }
}
