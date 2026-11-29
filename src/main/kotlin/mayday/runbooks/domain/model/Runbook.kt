package mayday.runbooks.domain.model

import kotlinx.serialization.Serializable
import mayday.alerting.domain.model.Alert
import mayday.shared.domain.model.Actor
import mayday.shared.domain.model.Ts

/**
 * A standard operating procedure that a person approved for agentic use on one type of alert.
 * [allowedTools]: the write tools that an agent can call while it follows the runbook. `resolve_alert` lets it resolve the alert.
 */
@Serializable
data class Runbook(
    val id: String,
    val teamId: String,
    val title: String,
    val body: String,
    val match: AlertMatch,
    val allowedTools: List<String> = emptyList(),
    val status: RunbookStatus = RunbookStatus.DRAFT,
    val approvedBy: Actor? = null,
    val approvedAt: Ts? = null,
    val revokedBy: Actor? = null,
    val revokedAt: Ts? = null,
    val createdBy: Actor,
    val createdAt: Ts,
    val updatedAt: Ts,
    val version: Long = 1,
) {
    val approved: Boolean get() = status == RunbookStatus.APPROVED

    fun allows(tool: String) = tool in allowedTools || tool in READ_TOOLS

    fun covers(alert: Alert) = approved && alert.teamId == teamId && match.matches(alert)

    companion object {
        const val RESOLVE = "resolve_alert"

        /** Mayday tools that only read. An agent that follows a runbook can always call them. */
        val READ_TOOLS = setOf("list_incidents", "get_incident", "list_alerts", "get_alert", "list_teams", "get_on_call", "get_settings", "list_runbooks", "get_runbook")
    }
}
