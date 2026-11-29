package mayday.escalation.domain.model

import kotlinx.serialization.Serializable
import mayday.shared.domain.model.Severity

@Serializable
data class PageNotice(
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
    val recipients: List<PageRecipient>,
)
