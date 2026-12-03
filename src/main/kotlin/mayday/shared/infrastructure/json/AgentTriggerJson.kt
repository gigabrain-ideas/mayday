package mayday.shared.infrastructure.json

import kotlinx.serialization.Serializable
import mayday.agents.domain.model.AgentAction
import mayday.agents.domain.model.AgentTrigger
import mayday.agents.domain.model.TriggerEvent
import mayday.shared.domain.model.Severity

@Serializable
data class AgentTriggerJson(
    val event: TriggerEvent = TriggerEvent.ALERT_CREATED,
    val minSeverity: Severity = Severity.SEV2,
    val teamIds: List<String> = emptyList(),
    val action: AgentAction = AgentAction.ANALYZE,
)

fun AgentTrigger.toJson() = AgentTriggerJson(event = event, minSeverity = minSeverity, teamIds = teamIds, action = action)

fun AgentTriggerJson.toDomain() = AgentTrigger(event = event, minSeverity = minSeverity, teamIds = teamIds, action = action)
