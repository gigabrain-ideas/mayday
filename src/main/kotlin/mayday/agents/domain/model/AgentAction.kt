package mayday.agents.domain.model

enum class AgentAction(
    val label: String,
    val writes: Boolean,
) {
    ANALYZE("Analyze", false),
    REMEDIATE("Remediate", true),
    PATCH("Create patch", true),
    TIMELINE("Update timeline", false),
    POSTMORTEM("Draft postmortem", false),
    RUNBOOK("Draft runbook", false),
    ALERT_RULE("Propose alert rule", true),
}
