package mayday.shared.ports.secondary

import mayday.agents.ports.secondary.AgentRepository
import mayday.agents.ports.secondary.ConfigRepository
import mayday.agents.ports.secondary.McpServerRepository
import mayday.agents.ports.secondary.RunRepository
import mayday.alerting.ports.secondary.AlertRepository
import mayday.directory.ports.secondary.ProjectRepository
import mayday.directory.ports.secondary.TeamRepository
import mayday.escalation.ports.secondary.EscalationPolicyRepository
import mayday.escalation.ports.secondary.EscalationRepository
import mayday.identity.ports.secondary.GroupRepository
import mayday.identity.ports.secondary.UserRepository
import mayday.incidents.ports.secondary.IncidentRepository
import mayday.incidents.ports.secondary.TimelineRepository
import mayday.oncall.ports.secondary.OverrideRepository
import mayday.oncall.ports.secondary.ScheduleRepository
import mayday.policy.ports.secondary.ChangeRequestRepository
import mayday.policy.ports.secondary.SettingRepository
import mayday.reporting.ports.secondary.ReportSource
import mayday.runbooks.ports.secondary.RunbookRepository

/** All repositories of one storage adapter. The PostgreSQL and the memory store implement it; [StoreContract] tests both. */
interface Store {
    val projects: ProjectRepository
    val teams: TeamRepository
    val users: UserRepository
    val settings: SettingRepository
    val changeRequests: ChangeRequestRepository
    val incidents: IncidentRepository
    val timeline: TimelineRepository
    val alerts: AlertRepository
    val reportSource: ReportSource
    val agents: AgentRepository
    val runs: RunRepository
    val mcpServers: McpServerRepository
    val schedules: ScheduleRepository
    val overrides: OverrideRepository
    val escalationPolicies: EscalationPolicyRepository
    val runbooks: RunbookRepository
    val escalations: EscalationRepository
    val groups: GroupRepository
    val config: ConfigRepository
}
