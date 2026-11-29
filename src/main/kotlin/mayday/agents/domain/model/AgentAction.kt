package mayday.agents.domain.model

import kotlinx.serialization.Serializable

@Serializable
enum class AgentAction(val label: String, val writes: Boolean) {
    ANALYZE("Analyze", false),
    REMEDIATE("Remediate", true),
    PATCH("Create patch", true),
    TIMELINE("Update timeline", false),
    POSTMORTEM("Draft postmortem", false),
    RUNBOOK("Generate runbook", false),
}
