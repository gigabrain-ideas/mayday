package mayday.alerting.domain.services

import mayday.alerting.domain.model.Alert
import mayday.alerting.domain.model.AlertFilter
import mayday.alerting.domain.primary.AlertQueries
import mayday.alerting.domain.secondary.AlertRepository
import mayday.organization.domain.services.CanRead
import mayday.shared.domain.model.NotFound
import mayday.shared.domain.model.Page
import org.springframework.stereotype.Service
import java.util.UUID

@Service
class AlertQueryService(
    private val alerts: AlertRepository,
) : AlertQueries {
    @CanRead
    override suspend fun get(id: UUID): Alert = alerts.get(id) ?: throw NotFound("Alert")

    @CanRead
    override suspend fun list(
        filter: AlertFilter,
        cursor: String?,
        limit: Int,
    ): Page<Alert> = alerts.list(filter, cursor, limit.coerceIn(1, 200))

    @CanRead
    override suspend fun count(filter: AlertFilter): Long = alerts.count(filter)
}
