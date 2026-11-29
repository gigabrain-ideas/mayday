package mayday.infrastructure.documents

import mayday.agents.domain.model.AgentConfig
import mayday.agents.domain.model.AgentRun
import mayday.agents.domain.model.LlmConfig
import mayday.agents.domain.model.McpServerConfig
import mayday.alerting.domain.model.Alert
import mayday.directory.domain.model.Project
import mayday.directory.domain.model.Team
import mayday.escalation.domain.model.Escalation
import mayday.escalation.domain.model.EscalationPolicy
import mayday.identity.domain.model.ApiToken
import mayday.identity.domain.model.DirectoryGroup
import mayday.identity.domain.model.User
import mayday.incidents.domain.model.Incident
import mayday.incidents.domain.model.TimelineEntry
import mayday.oncall.domain.model.Schedule
import mayday.oncall.domain.model.ScheduleOverride
import mayday.policy.domain.model.ChangeRequest
import mayday.policy.domain.model.SettingValue
import mayday.runbooks.domain.model.Runbook

/** The stored form of each domain object that the storage adapters keep as a JSON document. */
object Documents {
    val agentConfig = DocumentCodec(AgentConfigDocument.serializer(), AgentConfig::toDocument, AgentConfigDocument::toDomain)
    val agentRun = DocumentCodec(AgentRunDocument.serializer(), AgentRun::toDocument, AgentRunDocument::toDomain)
    val alert = DocumentCodec(AlertDocument.serializer(), Alert::toDocument, AlertDocument::toDomain)
    val apiToken = DocumentCodec(ApiTokenDocument.serializer(), ApiToken::toDocument, ApiTokenDocument::toDomain)
    val changeRequest = DocumentCodec(ChangeRequestDocument.serializer(), ChangeRequest::toDocument, ChangeRequestDocument::toDomain)
    val directoryGroup = DocumentCodec(DirectoryGroupDocument.serializer(), DirectoryGroup::toDocument, DirectoryGroupDocument::toDomain)
    val escalation = DocumentCodec(EscalationDocument.serializer(), Escalation::toDocument, EscalationDocument::toDomain)
    val escalationPolicy = DocumentCodec(EscalationPolicyDocument.serializer(), EscalationPolicy::toDocument, EscalationPolicyDocument::toDomain)
    val incident = DocumentCodec(IncidentDocument.serializer(), Incident::toDocument, IncidentDocument::toDomain)
    val llmConfig = DocumentCodec(LlmConfigDocument.serializer(), LlmConfig::toDocument, LlmConfigDocument::toDomain)
    val mcpServerConfig = DocumentCodec(McpServerConfigDocument.serializer(), McpServerConfig::toDocument, McpServerConfigDocument::toDomain)
    val project = DocumentCodec(ProjectDocument.serializer(), Project::toDocument, ProjectDocument::toDomain)
    val runbook = DocumentCodec(RunbookDocument.serializer(), Runbook::toDocument, RunbookDocument::toDomain)
    val schedule = DocumentCodec(ScheduleDocument.serializer(), Schedule::toDocument, ScheduleDocument::toDomain)
    val scheduleOverride = DocumentCodec(ScheduleOverrideDocument.serializer(), ScheduleOverride::toDocument, ScheduleOverrideDocument::toDomain)
    val settingValue = DocumentCodec(SettingValueDocument.serializer(), SettingValue::toDocument, SettingValueDocument::toDomain)
    val team = DocumentCodec(TeamDocument.serializer(), Team::toDocument, TeamDocument::toDomain)
    val timelineEntry = DocumentCodec(TimelineEntryDocument.serializer(), TimelineEntry::toDocument, TimelineEntryDocument::toDomain)
    val user = DocumentCodec(UserDocument.serializer(), User::toDocument, UserDocument::toDomain)
}
