package mayday.alerting



/** Runs a hook after the alerts for added teams are raised, like a concurrent writer. */
class HookedIncidentAlerts(private val real: mayday.alerting.AlertService) : mayday.incidents.IncidentAlerts by real {
    var afterAddedTeams: suspend () -> Unit = {}

    override suspend fun raiseForAddedTeams(incident: mayday.incidents.Incident, teamIds: List<String>, actor: mayday.shared.domain.model.Actor) =
        real.raiseForAddedTeams(incident, teamIds, actor).also { afterAddedTeams() }
}

@org.springframework.boot.test.context.TestConfiguration(proxyBeanMethods = false)
class HookedIncidentAlertsConfig {
    @org.springframework.context.annotation.Bean @org.springframework.context.annotation.Primary
    fun hookedIncidentAlerts(@org.springframework.context.annotation.Lazy real: mayday.alerting.AlertService) = HookedIncidentAlerts(real)
}
