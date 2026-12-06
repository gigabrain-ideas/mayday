package mayday.shared.domain.secondary.inmemory.documents

import kotlinx.serialization.Serializable
import mayday.agents.domain.model.AgentAction
import mayday.agents.domain.model.AgentTrigger
import mayday.agents.domain.model.TriggerEvent
import mayday.shared.domain.model.Severity
import mayday.shared.infrastructure.json.Id

@Serializable
data class AgentTriggerDocument(
    val event: TriggerEvent = TriggerEvent.ALERT_CREATED,
    val minSeverity: Severity = Severity.SEV2,
    val teamIds: List<Id> = emptyList(),
    val action: AgentAction = AgentAction.ANALYZE,
)

fun AgentTrigger.toDocument() = AgentTriggerDocument(event = event, minSeverity = minSeverity, teamIds = teamIds, action = action)

fun AgentTriggerDocument.toDomain() = AgentTrigger(event = event, minSeverity = minSeverity, teamIds = teamIds, action = action)
