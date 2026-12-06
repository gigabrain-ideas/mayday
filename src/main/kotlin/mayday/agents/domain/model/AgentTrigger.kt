package mayday.agents.domain.model

import mayday.shared.domain.model.Severity
import java.util.UUID

data class AgentTrigger(
    val event: TriggerEvent = TriggerEvent.ALERT_CREATED,
    val minSeverity: Severity = Severity.SEV2,
    val teamIds: List<UUID> = emptyList(),
    val action: AgentAction = AgentAction.ANALYZE,
)
