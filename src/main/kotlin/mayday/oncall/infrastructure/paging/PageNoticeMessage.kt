package mayday.oncall.infrastructure.paging

import kotlinx.serialization.Serializable
import mayday.oncall.domain.model.PageNotice
import mayday.shared.domain.model.Severity
import mayday.shared.infrastructure.json.Id

@Serializable
data class PageNoticeMessage(
    val alertId: Id,
    val alertTitle: String,
    val alertUrl: String,
    val severity: Severity,
    val teamId: Id,
    val policyId: Id,
    val policyName: String,
    val level: Int,
    val cycle: Int,
    val manual: Boolean,
    val recipients: List<PageRecipientMessage>,
)

fun PageNotice.toMessage(publicUrl: String) =
    PageNoticeMessage(
        alertId = alertId,
        alertTitle = alertTitle,
        alertUrl = "$publicUrl/alerts/$alertId",
        severity = severity,
        teamId = teamId,
        policyId = policyId,
        policyName = policyName,
        level = level,
        cycle = cycle,
        manual = manual,
        recipients = recipients.map { it.toMessage() },
    )
