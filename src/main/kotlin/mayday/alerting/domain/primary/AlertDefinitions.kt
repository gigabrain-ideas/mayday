package mayday.alerting.domain.primary

import mayday.alerting.domain.model.AlertDefinition
import mayday.alerting.domain.model.AlertDefinitionInput
import mayday.alerting.domain.model.AlertSignal

/** Definitions of alert types: they map signals to teams and set the dedup scope. */
interface AlertDefinitions {
    /** The definitions of one team, or all definitions when [teamRef] is null. */
    suspend fun list(teamRef: String?): List<AlertDefinition>

    suspend fun get(id: String): AlertDefinition

    /** A team lead of each team of the definition creates, changes and deletes it. */
    suspend fun create(input: AlertDefinitionInput): AlertDefinition

    suspend fun update(
        id: String,
        input: AlertDefinitionInput,
        expectedVersion: Long?,
    ): AlertDefinition

    suspend fun delete(id: String)

    /** The definition that takes [signal]: the most specific match wins, then the oldest definition. */
    suspend fun matchFor(signal: AlertSignal): AlertDefinition?
}
