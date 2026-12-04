package mayday.alerting.domain.secondary

import mayday.alerting.domain.model.AlertDefinition

interface AlertDefinitionRepository {
    suspend fun get(id: String): AlertDefinition?

    suspend fun list(): List<AlertDefinition>

    suspend fun save(
        definition: AlertDefinition,
        expectedVersion: Long?,
    )

    suspend fun delete(id: String)
}
