package mayday.shared.domain.secondary.inmemory.documents

import mayday.agents.domain.model.Agent
import mayday.agents.domain.model.AgentRun
import mayday.agents.domain.model.LlmConfig
import mayday.agents.domain.model.McpServerConfig
import mayday.alerting.domain.model.Alert
import mayday.alerting.domain.model.AlertDefinition
import mayday.history.domain.model.ActivityEntry
import mayday.history.domain.model.Subject
import mayday.incidents.domain.model.Incident
import mayday.oncall.domain.model.Escalation
import mayday.oncall.domain.model.EscalationPolicy
import mayday.oncall.domain.model.Schedule
import mayday.oncall.domain.model.ScheduleOverride
import mayday.organization.domain.model.DirectoryGroup
import mayday.organization.domain.model.Project
import mayday.organization.domain.model.Team
import mayday.organization.domain.model.User
import mayday.policy.domain.model.ChangeRequest
import mayday.policy.domain.model.SettingValue
import mayday.runbooks.domain.model.Runbook

/** The stored form of each domain object that the storage adapters keep as a JSON document. */
object Documents {
    val agentConfig = DocumentCodec(AgentConfigDocument.serializer(), Agent::toDocument, AgentConfigDocument::toDomain)
    val agentRun = DocumentCodec(AgentRunDocument.serializer(), AgentRun::toDocument, AgentRunDocument::toDomain)
    val alertDefinition =
        DocumentCodec(AlertDefinitionDocument.serializer(), AlertDefinition::toDocument, AlertDefinitionDocument::toDomain)
    val alert = DocumentCodec(AlertDocument.serializer(), Alert::toDocument, AlertDocument::toDomain)
    val changeRequest = DocumentCodec(ChangeRequestDocument.serializer(), ChangeRequest::toDocument, ChangeRequestDocument::toDomain)
    val directoryGroup = DocumentCodec(DirectoryGroupDocument.serializer(), DirectoryGroup::toDocument, DirectoryGroupDocument::toDomain)
    val escalation = DocumentCodec(EscalationDocument.serializer(), Escalation::toDocument, EscalationDocument::toDomain)
    val escalationPolicy =
        DocumentCodec(EscalationPolicyDocument.serializer(), EscalationPolicy::toDocument, EscalationPolicyDocument::toDomain)
    val incident = DocumentCodec(IncidentDocument.serializer(), Incident::toDocument, IncidentDocument::toDomain)
    val llmConfig = DocumentCodec(LlmConfigDocument.serializer(), LlmConfig::toDocument, LlmConfigDocument::toDomain)
    val mcpServerConfig =
        DocumentCodec(McpServerConfigDocument.serializer(), McpServerConfig::toDocument, McpServerConfigDocument::toDomain)
    val project = DocumentCodec(ProjectDocument.serializer(), Project::toDocument, ProjectDocument::toDomain)
    val runbook = DocumentCodec(RunbookDocument.serializer(), Runbook::toDocument, RunbookDocument::toDomain)
    val schedule = DocumentCodec(ScheduleDocument.serializer(), Schedule::toDocument, ScheduleDocument::toDomain)
    val scheduleOverride =
        DocumentCodec(ScheduleOverrideDocument.serializer(), ScheduleOverride::toDocument, ScheduleOverrideDocument::toDomain)
    val settingValue = DocumentCodec(SettingValueDocument.serializer(), SettingValue::toDocument, SettingValueDocument::toDomain)
    val team = DocumentCodec(TeamDocument.serializer(), Team::toDocument, TeamDocument::toDomain)
    val activityEntry = DocumentCodec(ActivityEntryDocument.serializer(), ActivityEntry::toDocument, ActivityEntryDocument::toDomain)
    val user = DocumentCodec(UserDocument.serializer(), User::toDocument, UserDocument::toDomain)
}
