package mayday.incidents.domain.secondary

import mayday.incidents.domain.model.Incident
import mayday.incidents.domain.model.RaisedAlert
import mayday.shared.domain.model.Actor
import java.util.UUID

/**
 * Port that the alerting context implements: a declared incident raises alerts for its responder teams, and they follow its status.
 * The alerts of an incident are the alerts that point to it, so the incident is saved first.
 */
interface IncidentAlerts {
    /** After a new incident is saved: point the existing [alertIds] to it. Returns the ids of the alerts that exist. */
    suspend fun link(
        incident: Incident,
        alertIds: List<UUID>,
    ): List<UUID>

    /** After a new incident is saved: save one alert for each responder team that points to it. */
    suspend fun raiseFor(incident: Incident): List<RaisedAlert>

    /**
     * Before an update that adds responder teams is saved: raise alerts for the added teams while nobody is on the incident.
     * Raises none when a person acknowledged the incident or one of its alerts, or when the incident is closed. An acknowledgement by an automated agent does not count.
     */
    suspend fun raiseForAddedTeams(
        incident: Incident,
        teamIds: List<UUID>,
        actor: Actor,
    ): List<RaisedAlert>

    /** When the update that raised alerts fails to save: resolve those alerts and remove their link to the incident. They were never announced. */
    suspend fun withdraw(
        alertIds: List<UUID>,
        actor: Actor,
    )

    /** After the incident is saved: announce the raised alerts and start their escalation. */
    suspend fun raised(
        incident: Incident,
        alertIds: List<UUID>,
    )

    /** After a status change or a human acknowledgement: acknowledge the raised alerts (with the actor of the change), resolve them when the incident closes. */
    suspend fun statusChanged(
        incident: Incident,
        actor: Actor,
    )
}
