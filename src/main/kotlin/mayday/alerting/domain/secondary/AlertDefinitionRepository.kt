package mayday.alerting.domain.secondary

import mayday.alerting.domain.model.AlertDefinition
import java.util.UUID

interface AlertDefinitionRepository {
    suspend fun get(id: UUID): AlertDefinition?

    suspend fun list(): List<AlertDefinition>

    suspend fun save(
        definition: AlertDefinition,
        expectedVersion: Long?,
    )

    suspend fun delete(id: UUID)
}
