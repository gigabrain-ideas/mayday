package mayday.oncall.domain.model

import mayday.shared.domain.model.Severity
import java.util.UUID

data class PageNotice(
    val alertId: UUID,
    val alertTitle: String,
    val alertUrl: String,
    val severity: Severity,
    val teamId: UUID,
    val policyId: UUID,
    val policyName: String,
    val level: Int,
    val cycle: Int,
    val manual: Boolean,
    val recipients: List<PageRecipient>,
)
