package mayday.alerting.domain.primary

import mayday.alerting.domain.model.AlertDefinition
import mayday.alerting.domain.model.AlertDefinitionInput
import mayday.alerting.domain.model.AlertSignal
import java.util.UUID

/** Definitions of alert types: they map signals to teams and set the dedup scope. */
interface AlertDefinitions {
    /** The definitions of one team, or all definitions when [teamId] is null. */
    suspend fun list(teamId: UUID?): List<AlertDefinition>

    suspend fun get(id: UUID): AlertDefinition

    /** A team lead of each team of the definition creates, changes and deletes it. */
    suspend fun create(input: AlertDefinitionInput): AlertDefinition

    suspend fun update(
        id: UUID,
        input: AlertDefinitionInput,
        expectedVersion: Long?,
    ): AlertDefinition

    suspend fun delete(id: UUID)

    /** The definition that takes [signal]: the most specific match wins, then the oldest definition. */
    suspend fun matchFor(signal: AlertSignal): AlertDefinition?
}
