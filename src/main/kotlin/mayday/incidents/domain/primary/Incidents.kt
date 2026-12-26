package mayday.incidents.domain.primary

import mayday.history.domain.model.ActivityEntry
import mayday.history.domain.model.ActivityKind
import mayday.history.domain.model.Subject
import mayday.incidents.domain.model.Incident
import mayday.incidents.domain.model.IncidentPatch
import mayday.incidents.domain.model.NewIncident
import mayday.incidents.domain.model.PostmortemInput
import mayday.shared.domain.model.Actor
import java.time.Instant
import java.util.UUID

/** Incidents: declare, update, resolve, timeline entries and the postmortem. Reads are in [IncidentQueries]. */
interface Incidents {
    suspend fun declare(input: NewIncident): Incident

    /**
     * Used by the alerting context; the trigger is a policy decision, not a user action.
     * The incident and its link to [alertId] are one save. Fails with Conflict when the alert already has an incident.
     */
    suspend fun declareFromAlert(
        input: NewIncident,
        alertId: UUID,
    ): Incident

    suspend fun update(
        id: UUID,
        patch: IncidentPatch,
    ): Incident

    suspend fun addEntry(
        id: UUID,
        text: String,
        kind: ActivityKind = ActivityKind.NOTE,
        at: Instant? = null,
        data: Map<String, String> = emptyMap(),
    ): ActivityEntry

    suspend fun systemEntry(
        incidentId: UUID,
        kind: ActivityKind,
        actor: Actor,
        text: String,
        data: Map<String, String> = emptyMap(),
    )

    suspend fun savePostmortem(
        id: UUID,
        input: PostmortemInput,
    ): Incident

    suspend fun saveResolution(
        id: UUID,
        notes: String,
    ): Incident
}
