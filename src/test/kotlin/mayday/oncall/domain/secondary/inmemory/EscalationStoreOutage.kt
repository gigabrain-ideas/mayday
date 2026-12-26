package mayday.oncall.domain.secondary.inmemory

import mayday.Resettable
import mayday.oncall.domain.model.Escalation
import mayday.oncall.domain.secondary.EscalationRepository
import mayday.shared.domain.model.Unavailable
import org.springframework.beans.factory.config.BeanPostProcessor
import org.springframework.boot.test.context.TestComponent
import java.util.concurrent.atomic.AtomicInteger

/** The next [failures] saves of an escalation fail, like a busy database. */
@TestComponent
class EscalationStoreOutage :
    BeanPostProcessor,
    Resettable {
    val failures = AtomicInteger()

    override fun reset() = failures.set(0)

    override fun postProcessAfterInitialization(
        bean: Any,
        beanName: String,
    ): Any =
        if (beanName != "escalationRepository" || bean !is EscalationRepository) {
            bean
        } else {
            object : EscalationRepository by bean {
                override suspend fun save(
                    escalation: Escalation,
                    expectedVersion: Long?,
                ) {
                    if (failures.getAndUpdate { maxOf(0, it - 1) } > 0) throw Unavailable("The database is busy. Try again.")
                    bean.save(escalation, expectedVersion)
                }
            }
        }
}
