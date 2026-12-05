package mayday.runbooks.domain.model

import mayday.alerting.domain.model.Alert
import mayday.shared.domain.model.Actor
import java.time.Instant
import java.util.UUID

/**
 * A standard operating procedure that a person approved for agentic use on one type of alert.
 * [allowedTools]: the write tools that an agent can call while it follows the runbook. `resolve_alert` lets it resolve the alert.
 */
data class Runbook(
    val id: UUID,
    /** The teams that own the runbook. At least one. */
    val teamIds: List<UUID>,
    val title: String,
    val body: String,
    val match: AlertMatch,
    val allowedTools: List<String> = emptyList(),
    val status: RunbookStatus = RunbookStatus.DRAFT,
    /** The team that proposed the current text. */
    val proposedByTeam: UUID? = null,
    /** The team that proposed the last approved text. A member of this team approves the next change. */
    val amendedByTeam: UUID? = null,
    /** The approval of an admin of [proposedByTeam] for the current text. */
    val proposerApproval: RunbookApproval? = null,
    /** The approval of a member of [amendedByTeam] for the current text. */
    val amenderApproval: RunbookApproval? = null,
    val approvedBy: Actor? = null,
    val approvedAt: Instant? = null,
    val revokedBy: Actor? = null,
    val revokedAt: Instant? = null,
    val createdBy: Actor,
    val createdAt: Instant,
    val updatedAt: Instant,
    val version: Long = 1,
) {
    val approved: Boolean get() = status == RunbookStatus.APPROVED

    /** The approvals that the current text still needs: an admin of the proposing team, and a member of the team that last amended it. */
    val approvalsComplete: Boolean get() = proposerApproval != null && (amendedByTeam == null || amenderApproval != null)

    fun allows(tool: String) = tool in allowedTools || tool in READ_TOOLS

    fun covers(alert: Alert) = approved && alert.teamIds.any { it in teamIds } && match.matches(alert)

    companion object {
        const val RESOLVE = "resolve_alert"

        /** Mayday tools that only read. An agent that follows a runbook can always call them. */
        val READ_TOOLS =
            setOf(
                "list_incidents",
                "get_incident",
                "list_alerts",
                "get_alert",
                "list_teams",
                "get_on_call",
                "get_settings",
                "list_runbooks",
                "get_runbook",
            )
    }
}
