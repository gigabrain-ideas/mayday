package mayday.agents.domain.model

import mayday.shared.domain.model.Severity

data class AgentTrigger(
    val event: TriggerEvent = TriggerEvent.ALERT_CREATED,
    val minSeverity: Severity = Severity.SEV2,
    val teamIds: List<String> = emptyList(),
    val action: AgentAction = AgentAction.ANALYZE,
)
