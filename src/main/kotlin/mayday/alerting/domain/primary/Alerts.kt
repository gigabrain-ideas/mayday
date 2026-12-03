package mayday.alerting.domain.primary

import mayday.identity.domain.model.Principal
import mayday.shared.domain.model.Actor
import mayday.shared.domain.model.Page
import mayday.alerting.domain.model.Alert
import mayday.alerting.domain.model.AlertFilter
import mayday.alerting.domain.model.AlertSignal
import mayday.alerting.domain.model.IngestResult

/** Alerts: intake from monitoring sources, acknowledge, resolve and the link to incidents. */
interface Alerts {
    suspend fun get(by: Principal, id: String): Alert

    suspend fun list(by: Principal, filter: AlertFilter, cursor: String?, limit: Int): Page<Alert>

    suspend fun count(by: Principal, filter: AlertFilter): Long

    suspend fun ingest(by: Principal, signal: AlertSignal): IngestResult

    suspend fun acknowledge(by: Principal, id: String): Alert

    /** A person who resolves an alert that an automated agent resolved confirms that resolve. */
    suspend fun resolve(by: Principal, id: String, note: String = ""): Alert

    /**
     * An agent that follows a runbook raises the alert to a person: it failed, or the case is not in the runbook.
     * A resolve under the runbook then needs a person too. Paging starts when it does not go on already.
     */
    suspend fun raiseToHuman(id: String, agent: Actor, reason: String): Alert?

    suspend fun addUpdate(by: Principal, id: String, text: String): Alert

    suspend fun linkIncident(by: Principal, id: String, incidentRef: String): Alert
}
