package mayday.reporting.domain.model

import kotlinx.serialization.Serializable
import mayday.shared.domain.model.Severity
import mayday.shared.domain.model.Ts

@Serializable
data class ReportQuery(
    val teamIds: List<String> = emptyList(),
    val from: Ts,
    val to: Ts,
    val severities: List<Severity> = emptyList(),
)
