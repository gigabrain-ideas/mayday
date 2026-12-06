package mayday.alerting.domain.primary

import mayday.alerting.domain.model.Alert
import mayday.alerting.domain.model.AlertSignal
import mayday.alerting.domain.model.IngestResult
import mayday.shared.domain.model.Actor
import java.util.UUID

/** Alerts: intake from monitoring sources, acknowledge, resolve and the link to incidents. */
interface Alerts {
    suspend fun ingest(signal: AlertSignal): IngestResult

    suspend fun acknowledge(id: UUID): Alert

    /** A person who resolves an alert that an automated agent resolved confirms that resolve. */
    suspend fun resolve(
        id: UUID,
        note: String = "",
    ): Alert

    /**
     * An agent that follows a runbook raises the alert to a person: it failed, or the case is not in the runbook.
     * A resolve under the runbook then needs a person too. Paging starts when it does not go on already.
     */
    suspend fun raiseToHuman(
        id: UUID,
        agent: Actor,
        reason: String,
    ): Alert?

    suspend fun addUpdate(
        id: UUID,
        text: String,
    ): Alert

    suspend fun linkIncident(
        id: UUID,
        incidentId: UUID,
    ): Alert
}
