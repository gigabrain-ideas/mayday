package mayday.oncall.infrastructure.paging

import kotlinx.serialization.Serializable
import mayday.oncall.domain.model.PageNotice
import mayday.shared.domain.model.Severity

@Serializable
data class PageNoticeMessage(
    val alertId: String,
    val alertTitle: String,
    val alertUrl: String,
    val severity: Severity,
    val teamId: String,
    val policyId: String,
    val policyName: String,
    val level: Int,
    val cycle: Int,
    val manual: Boolean,
    val recipients: List<PageRecipientMessage>,
)

fun PageNotice.toMessage() =
    PageNoticeMessage(
        alertId = alertId,
        alertTitle = alertTitle,
        alertUrl = alertUrl,
        severity = severity,
        teamId = teamId,
        policyId = policyId,
        policyName = policyName,
        level = level,
        cycle = cycle,
        manual = manual,
        recipients = recipients.map { it.toMessage() },
    )
