package mayday.incidents.domain.secondary.inmemory

import mayday.Resettable
import mayday.alerting.domain.services.AlertService
import mayday.incidents.domain.model.Incident
import mayday.incidents.domain.secondary.IncidentAlerts
import mayday.shared.domain.model.Actor
import org.springframework.boot.test.context.TestComponent
import org.springframework.context.annotation.Lazy
import org.springframework.context.annotation.Primary
import java.util.UUID

/** Runs a hook after the alerts for added teams are raised, like a concurrent writer. */
@TestComponent
@Primary
class HookedIncidentAlerts(
    @Lazy private val real: AlertService,
) : IncidentAlerts by real,
    Resettable {
    var afterAddedTeams: suspend () -> Unit = {}

    override fun reset() {
        afterAddedTeams = {}
    }

    override suspend fun raiseForAddedTeams(
        incident: Incident,
        teamIds: List<UUID>,
        actor: Actor,
    ) = real.raiseForAddedTeams(incident, teamIds, actor).also { afterAddedTeams() }
}
