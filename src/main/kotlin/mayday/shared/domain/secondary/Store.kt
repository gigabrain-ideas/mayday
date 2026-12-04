package mayday.shared.domain.secondary

import mayday.agents.domain.secondary.AgentRepository
import mayday.agents.domain.secondary.RunRepository
import mayday.alerting.domain.secondary.AlertRepository
import mayday.alerting.domain.secondary.AlertDefinitionRepository
import mayday.organization.domain.secondary.ProjectRepository
import mayday.organization.domain.secondary.TeamRepository
import mayday.escalation.domain.secondary.EscalationPolicyRepository
import mayday.escalation.domain.secondary.EscalationRepository
import mayday.organization.domain.secondary.GroupRepository
import mayday.organization.domain.secondary.UserRepository
import mayday.incidents.domain.secondary.IncidentRepository
import mayday.history.domain.secondary.ActivityRepository
import mayday.oncall.domain.secondary.OverrideRepository
import mayday.oncall.domain.secondary.ScheduleRepository
import mayday.policy.domain.secondary.ChangeRequestRepository
import mayday.policy.domain.secondary.SettingRepository
import mayday.reporting.domain.secondary.ReportSource
import mayday.runbooks.domain.secondary.RunbookRepository

/** All repositories of one storage adapter. The PostgreSQL and the memory store implement it; [StoreContract] tests both. */
interface Store {
    val projects: ProjectRepository
    val teams: TeamRepository
    val users: UserRepository
    val settings: SettingRepository
    val changeRequests: ChangeRequestRepository
    val incidents: IncidentRepository
    val activity: ActivityRepository
    val alerts: AlertRepository
    val alertDefinitions: AlertDefinitionRepository
    val reportSource: ReportSource
    val agents: AgentRepository
    val runs: RunRepository
    val schedules: ScheduleRepository
    val overrides: OverrideRepository
    val escalationPolicies: EscalationPolicyRepository
    val runbooks: RunbookRepository
    val escalations: EscalationRepository
    val groups: GroupRepository
}
