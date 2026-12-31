package mayday.chat.domain.services

import mayday.alerting.domain.model.Alert
import mayday.alerting.domain.model.AlertStatus
import mayday.alerting.domain.primary.Alerts
import mayday.chat.domain.model.ChatAnswer
import mayday.incidents.domain.model.NewIncident
import mayday.incidents.domain.primary.Incidents
import mayday.organization.domain.primary.Organization
import mayday.shared.domain.model.Ids
import mayday.shared.domain.model.Invalid
import mayday.shared.domain.model.Severity
import org.springframework.stereotype.Service

/** The commands that a person types in a chat. The caller is that person, so the rules of the use cases apply. No chat product is known here. */
@Service
class ChatCommands(
    private val alerts: Alerts,
    private val incidents: Incidents,
    private val organization: Organization,
) {
    suspend fun run(text: String): ChatAnswer {
        val (command, rest) = text.word()
        return when (command.lowercase()) {
            "declare" -> declare(rest)
            "ack" -> rest.word().let { (alert, _) -> alerts.acknowledge(alertId(alert)).answer() }
            "resolve" -> rest.word().let { (alert, note) -> alerts.resolve(alertId(alert), note).answer() }
            else -> ChatAnswer(HELP)
        }
    }

    private suspend fun declare(text: String): ChatAnswer {
        val (severity, afterSeverity) = text.word()
        val (team, title) = afterSeverity.word()
        val sev = Severity.entries.firstOrNull { it.name.equals(severity, ignoreCase = true) }
        if (sev == null || title.isEmpty()) throw Invalid("Write: $DECLARE")
        val incident =
            incidents.declare(NewIncident(title, severity = sev, teamIds = listOf(organization.teamByAlertLabel(team.lowercase()).id)))
        return ChatAnswer(
            "${incident.severity} declared.",
            ChatAnswer.Link("${incident.key} ${incident.title}", "/incidents/${incident.key}"),
        )
    }

    /** The id of the alert, or its link: people copy the address of the page. */
    private fun alertId(text: String) = Ids.of(text.substringBefore('?').trimEnd('/').substringAfterLast('/'), "alert id")

    private fun String.word(): Pair<String, String> = trim().split(BLANKS, 2).let { it[0] to it.getOrElse(1) { "" }.trim() }

    companion object {
        private val BLANKS = Regex("""\s+""")
        private const val DECLARE = "declare SEV2 checkout Card payments fail"
        const val HELP = "Commands:\n$DECLARE\nack <alert id or link>\nresolve <alert id or link> <what fixed it>"
    }
}

/** The state of an alert in words: who took it and who resolved it. */
fun Alert.answer() =
    ChatAnswer(
        when (status) {
            AlertStatus.FIRING -> {
                "$severity is firing."
            }

            AlertStatus.ACKNOWLEDGED -> {
                "$severity acknowledged by ${acknowledgedBy?.name}."
            }

            AlertStatus.RESOLVED -> {
                "$severity resolved by ${resolvedBy?.name}." +
                    acknowledgedBy?.takeIf { it != resolvedBy }?.let { " Acknowledged by ${it.name}." }.orEmpty()
            }
        },
        ChatAnswer.Link(title, "/alerts/$id"),
    )
