package mayday.incidents.domain.secondary.inmemory

import mayday.Resettable
import mayday.incidents.domain.model.Incident
import mayday.incidents.domain.secondary.IncidentRepository
import mayday.shared.domain.model.Unavailable
import org.springframework.beans.factory.config.BeanPostProcessor
import org.springframework.boot.test.context.TestComponent
import java.util.UUID

/** The incident store refuses an incident that an alert opens while [down] is set, like a database outage. */
@TestComponent
class IncidentStoreOutage :
    BeanPostProcessor,
    Resettable {
    @Volatile var down = false

    override fun reset() {
        down = false
    }

    override fun postProcessAfterInitialization(
        bean: Any,
        beanName: String,
    ): Any =
        if (beanName != "incidentRepository" || bean !is IncidentRepository) {
            bean
        } else {
            object : IncidentRepository by bean {
                override suspend fun saveOpenedBy(
                    alertId: UUID,
                    incident: Incident,
                ) = if (down) throw Unavailable("The database is busy. Try again.") else bean.saveOpenedBy(alertId, incident)
            }
        }
}
