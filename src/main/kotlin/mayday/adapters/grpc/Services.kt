package mayday.adapters.grpc

import mayday.infrastructure.json.*
import mayday.directory.ports.primary.Directory
import com.google.protobuf.Empty
import com.google.protobuf.Timestamp
import io.micrometer.core.instrument.Gauge
import io.micrometer.core.instrument.MeterRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.springframework.beans.factory.DisposableBean
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.serialization.Serializable
import mayday.agents.ports.primary.Agents
import mayday.agents.ports.primary.LlmSettings
import mayday.agents.ports.primary.McpServers
import mayday.agents.ports.primary.AgentRuns as DomainAgentRuns
import mayday.alerting.ports.primary.Alerts
import mayday.escalation.ports.primary.Escalations
import mayday.identity.ports.primary.Identity
import mayday.incidents.ports.primary.Incidents
import mayday.oncall.ports.primary.OnCallSchedules
import mayday.identity.ports.primary.Provisioning
import mayday.reporting.ports.primary.Reports
import mayday.runbooks.ports.primary.Runbooks
import mayday.adapters.auth.Authenticator
import mayday.api.v1.*
import mayday.identity.domain.logic.Access
import mayday.shared.domain.model.DomainEvent
import mayday.shared.ports.secondary.EventBus
import mayday.shared.domain.model.Forbidden
import mayday.shared.domain.model.Invalid
import org.springframework.grpc.server.service.GrpcService
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.concurrent.atomic.AtomicInteger
import mayday.agents.domain.model.AgentAction
import mayday.agents.domain.model.SubjectKind
import mayday.alerting.domain.model.AlertStatus
import mayday.identity.domain.model.OrgRole
import mayday.identity.domain.model.OwnerKind
import mayday.identity.domain.model.TeamRole
import mayday.identity.domain.model.TokenScope
import mayday.incidents.domain.model.IncidentStatus
import mayday.policy.domain.model.ChangeRequestStatus
import mayday.policy.domain.model.Enforcement
import mayday.policy.domain.model.Scope
import mayday.shared.domain.model.Severity
import mayday.alerting.domain.model.AlertFilter
import mayday.audit.domain.model.AUDIT_SCHEMA
import mayday.audit.domain.model.SinkStats
import mayday.escalation.domain.model.EscalationPolicyInput
import mayday.incidents.domain.model.IncidentFilter
import mayday.incidents.domain.model.NewIncident
import mayday.infrastructure.audit.AuditLog
import mayday.oncall.domain.model.OverrideInput
import mayday.oncall.domain.model.ScheduleInput
import mayday.policy.domain.model.ORG_ID
import mayday.reporting.domain.model.ReportQuery
import mayday.runbooks.domain.model.RunbookInput
import mayday.shared.domain.model.ResourceExhausted
import mayday.agents.domain.model.LlmInput as DomainLlmInput
import mayday.alerting.domain.model.AlertSignal as DomainAlertSignal
import mayday.identity.domain.model.User as DomainUser
import mayday.incidents.domain.model.IncidentPatch as DomainIncidentPatch
import mayday.policy.domain.model.EffectiveSetting as DomainEffectiveSetting
import mayday.policy.domain.model.SettingDef as DomainSettingDef
import mayday.policy.domain.model.SettingValue as DomainSettingValue
import mayday.policy.ports.primary.Policy as DomainPolicy

private val EMPTY: Empty = Empty.getDefaultInstance()

private fun Int.orDefault(d: Int) = takeIf { it > 0 } ?: d
private fun Timestamp.instant(present: Boolean): Instant? = if (present) ProtoJson.instant(this) else null
private fun String.orNull() = takeIf { it.isNotBlank() }

@Serializable private data class MeView(val user: UserJson, val actorKind: String, val scopes: Set<TokenScope>, val agentReady: Boolean, val traceUrlTemplate: String, val agentAdminOrgAllowed: Boolean)
@Serializable private data class SettingsViewData(
    val schema: List<SettingDefJson>,
    val effective: List<EffectiveSettingJson>,
    val raw: List<SettingValueJson>,
)

@GrpcService
class AuthGrpc(private val auth: Authenticator, private val agents: Agents, private val identity: Identity, private val props: GrpcApiProperties) : AuthServiceGrpcKt.AuthServiceCoroutineImplBase() {
    override suspend fun getAuthConfig(request: Empty): AuthConfig =
        AuthConfig.newBuilder().setSso(auth.oidc != null).setDevLogin(auth.devLogin).setSsoName("Single sign-on").build()

    override suspend fun getMe(request: Empty): Me {
        val p = auth.caller()
        val u = p.user ?: throw Forbidden("Agent identities have no profile; use WhoAmI")
        return MeView(u.toJson(), p.actor.kind.name, p.scopes, agents.internalReady(), props.traceUrlTemplate.trim(), identity.agentAdminOrgAllowed()).into(Me.newBuilder()).build()
    }

    override suspend fun whoAmI(request: Empty): WhoAmIResponse {
        val p = auth.caller()
        return WhoAmIResponse.newBuilder().setActor(p.actor.name).setKind(p.actor.kind.name).setRole(p.role.name)
            .setOnBehalfOf(p.user?.email ?: "").setScopes(p.scopes.joinToString(" ")).build()
    }
}

@GrpcService
class UserGrpc(private val auth: Authenticator, private val identity: Identity) : UserServiceGrpcKt.UserServiceCoroutineImplBase() {

    override suspend fun listUsers(request: ListUsersRequest): UserPage {
        val caller = auth.caller()
        Access.requireRead(caller)
        if (request.idsCount > 0) return UserPage.newBuilder().addAllItems(identity.byIds(request.idsList).map { it.toJson().into(User.newBuilder()).build() }).build()
        val q = if (request.hasQ()) request.q else null
        val cursor = if (request.hasCursor()) request.cursor else null
        return identity.list(caller, q, cursor, request.limit.orDefault(50)).let { page ->
            UserPage.newBuilder().addAllItems(page.items.map { it.toJson().into(User.newBuilder()).build() }).also { b -> page.nextCursor?.let { b.setNextCursor(it) } }.build()
        }
    }

    override suspend fun createUser(request: CreateUserRequest): User =
        identity.createUser(auth.caller(), request.email, request.name, request.role.toDomain<OrgRole>() ?: OrgRole.MEMBER).toJson().into(User.newBuilder()).build()

    override suspend fun updateUser(request: UpdateUserRequest): User = identity.updateUser(
        auth.caller(), request.id,
        name = if (request.hasName()) request.name else null,
        role = request.role.toDomain<OrgRole>(),
        teamsUpdate = if (request.replaceTeams) request.teamsMap.mapValues { it.value.toDomain<TeamRole>() ?: throw Invalid("Team role is required") } else null,
        projectAdmin = if (request.replaceProjectAdmin) request.projectAdminList.toSet() else null,
        disabled = if (request.hasDisabled()) request.disabled else null,
    ).toJson().into(User.newBuilder()).build()

    override suspend fun listTokens(request: Empty): ApiTokens {
        val u = auth.caller().user ?: throw Forbidden("Only users have personal tokens")
        return identity.tokensOf(OwnerKind.USER, u.id).map { it.toJson() }.itemsInto(ApiTokens.newBuilder()).build()
    }

    override suspend fun issueToken(request: IssueTokenRequest): IssuedToken {
        val scopes = request.scopesList.mapNotNull { it.toDomain<TokenScope>() }.toSet().ifEmpty { setOf(TokenScope.READ) }
        val ttl = if (request.hasTtlDays()) Duration.ofDays(request.ttlDays) else null
        return identity.issueToken(auth.caller(), request.name, scopes, ttl).toJson().into(IssuedToken.newBuilder()).build()
    }

    override suspend fun revokeToken(request: IdRequest): Empty = EMPTY.also { identity.revokeToken(auth.caller(), request.id) }

    override suspend fun setAgentAdmin(request: SetAgentAdminRequest): User =
        identity.setAgentAdmin(auth.caller(), request.allow).toJson().into(User.newBuilder()).build()
}

@GrpcService
class DirectoryGrpc(private val auth: Authenticator, private val identity: Identity, private val provisioning: Provisioning, private val directory: Directory) : DirectoryServiceGrpcKt.DirectoryServiceCoroutineImplBase() {
    private suspend fun admin() = Access.requireAdmin(auth.caller())
    override suspend fun listProjects(request: Empty): Projects {
        Access.requireRead(auth.caller())
        return directory.projects().map { it.toJson() }.itemsInto(Projects.newBuilder()).build()
    }

    override suspend fun createProject(request: SaveProjectRequest): Project {
        admin()
        return directory.createProject(request.name, if (request.hasSlug()) request.slug else null, request.description).toJson().into(Project.newBuilder()).build()
    }

    override suspend fun updateProject(request: SaveProjectRequest): Project {
        admin()
        return directory.updateProject(request.id, request.name, request.description).toJson().into(Project.newBuilder()).build()
    }

    override suspend fun deleteProject(request: IdRequest): Empty = EMPTY.also { admin(); directory.deleteProject(request.id) }

    override suspend fun listTeams(request: Empty): Teams {
        Access.requireRead(auth.caller())
        return directory.teams().map { it.toJson() }.itemsInto(Teams.newBuilder()).build()
    }

    override suspend fun createTeam(request: SaveTeamRequest): Team {
        admin()
        val project = if (request.hasProjectId()) request.projectId.orNull() else null
        val created = directory.createTeam(request.name, if (request.hasSlug()) request.slug else null, project, request.description)
        val team = if (request.replaceGroups) linkGroups(created.id, request) else created
        return team.toJson().into(Team.newBuilder()).build()
    }

    override suspend fun updateTeam(request: SaveTeamRequest): Team {
        admin()
        val project = if (request.hasProjectId()) request.projectId else null
        val updated = directory.updateTeam(request.id, request.name, project, request.description)
        val team = if (request.replaceGroups) linkGroups(updated.id, request) else updated
        return team.toJson().into(Team.newBuilder()).build()
    }

    private suspend fun linkGroups(id: String, request: SaveTeamRequest) =
        provisioning.linkTeam(auth.caller(), id, request.memberGroupsList.toSet(), request.ownerGroupsList.toSet())

    override suspend fun deleteTeam(request: IdRequest): Empty = EMPTY.also { admin(); directory.deleteTeam(request.id) }

    override suspend fun listTeamMembers(request: IdRequest): TeamMembers =
        identity.teamMembers(auth.caller(), request.id).map { it.toJson() }.itemsInto(TeamMembers.newBuilder()).build()

    override suspend fun setTeamMember(request: SetTeamMemberRequest): Empty = EMPTY.also {
        identity.setTeamMember(auth.caller(), request.teamId, request.userId, request.role.toDomain<TeamRole>())
    }
}

@GrpcService
class OnCallGrpc(private val auth: Authenticator, private val onCall: OnCallSchedules) : OnCallServiceGrpcKt.OnCallServiceCoroutineImplBase() {

    override suspend fun listSchedules(request: ListSchedulesRequest): Schedules =
        onCall.schedules(auth.caller(), if (request.hasTeamId()) request.teamId.orNull() else null).map { it.toJson() }.itemsInto(Schedules.newBuilder()).build()

    override suspend fun getSchedule(request: IdRequest): Schedule = onCall.schedule(auth.caller(), request.id).toJson().into(Schedule.newBuilder()).build()

    override suspend fun createSchedule(request: SaveScheduleRequest): Schedule =
        onCall.create(auth.caller(), request.decode<ScheduleInputJson>().toDomain()).toJson().into(Schedule.newBuilder()).build()

    override suspend fun updateSchedule(request: SaveScheduleRequest): Schedule = onCall.update(
        auth.caller(), request.id, request.decode<ScheduleInputJson>().toDomain(), if (request.hasVersion()) request.version else null,
    ).toJson().into(Schedule.newBuilder()).build()

    override suspend fun deleteSchedule(request: IdRequest): Empty = EMPTY.also { onCall.delete(auth.caller(), request.id) }

    override suspend fun listOverrides(request: WindowRequest): ScheduleOverrides =
        onCall.overrides(auth.caller(), request.scheduleId, from(request), to(request)).map { it.toJson() }.itemsInto(ScheduleOverrides.newBuilder()).build()

    override suspend fun createOverride(request: CreateOverrideRequest): ScheduleOverride =
        onCall.createOverride(auth.caller(), request.decode<OverrideInputJson>().toDomain()).toJson().into(ScheduleOverride.newBuilder()).build()

    override suspend fun deleteOverride(request: IdRequest): Empty = EMPTY.also { onCall.deleteOverride(auth.caller(), request.id) }

    override suspend fun listShifts(request: WindowRequest): Shifts =
        onCall.shifts(auth.caller(), request.scheduleId, from(request), to(request)).map { it.toJson() }.itemsInto(Shifts.newBuilder()).build()

    override suspend fun getOnCall(request: GetOnCallRequest): OnCalls =
        onCall.onCall(auth.caller(), request.teamIdsList, request.at.instant(request.hasAt())).map { it.toJson() }.itemsInto(OnCalls.newBuilder()).build()

    private fun from(r: WindowRequest) = r.from.instant(r.hasFrom()) ?: throw Invalid("'from' is required")
    private fun to(r: WindowRequest) = r.to.instant(r.hasTo()) ?: throw Invalid("'to' is required")
}

@GrpcService
class EscalationGrpc(private val auth: Authenticator, private val escalation: Escalations) : EscalationServiceGrpcKt.EscalationServiceCoroutineImplBase() {

    override suspend fun listPolicies(request: ListEscalationPoliciesRequest): EscalationPolicies =
        escalation.policies(auth.caller(), request.teamId).map { it.toJson() }.itemsInto(EscalationPolicies.newBuilder()).build()

    override suspend fun getPolicy(request: IdRequest): EscalationPolicy = escalation.policy(auth.caller(), request.id).toJson().into(EscalationPolicy.newBuilder()).build()

    override suspend fun createPolicy(request: SaveEscalationPolicyRequest): EscalationPolicy =
        escalation.create(auth.caller(), request.decode<EscalationPolicyInputJson>().toDomain()).toJson().into(EscalationPolicy.newBuilder()).build()

    override suspend fun updatePolicy(request: SaveEscalationPolicyRequest): EscalationPolicy = escalation.update(
        auth.caller(), request.id, request.decode<EscalationPolicyInputJson>().toDomain(), if (request.hasVersion()) request.version else null,
    ).toJson().into(EscalationPolicy.newBuilder()).build()

    override suspend fun deletePolicy(request: IdRequest): Empty = EMPTY.also { escalation.delete(auth.caller(), request.id) }

    override suspend fun getEscalation(request: IdRequest): Escalation = escalation.escalation(auth.caller(), request.id).toJson().into(Escalation.newBuilder()).build()

    override suspend fun escalateNow(request: IdRequest): Escalation = escalation.escalateNow(auth.caller(), request.id).toJson().into(Escalation.newBuilder()).build()
}

@GrpcService
class IncidentGrpc(private val auth: Authenticator, private val incidents: Incidents, private val directory: Directory) : IncidentServiceGrpcKt.IncidentServiceCoroutineImplBase() {

    override suspend fun listIncidents(request: ListIncidentsRequest): IncidentPage {
        val p = auth.caller()
        val filter = IncidentFilter(
            statuses = if (request.open) IncidentStatus.entries.filter { it.open }.toSet()
            else request.statusList.mapNotNull { it.toDomain<IncidentStatus>() }.toSet(),
            severities = request.severityList.mapNotNull { it.toDomain<Severity>() }.toSet(),
            teamIds = request.teamList.map { directory.team(it).id }.toSet(),
            query = if (request.hasQ()) request.q else null,
            from = request.from.instant(request.hasFrom()),
            to = request.to.instant(request.hasTo()),
        )
        return incidents.list(p, filter, if (request.hasCursor()) request.cursor else null, request.limit.orDefault(50))
            .let(ProtoMappers::incidentPage)
    }

    override suspend fun declareIncident(request: DeclareIncidentRequest): Incident =
        ProtoMappers.incident(incidents.declare(auth.caller(), request.decode<NewIncidentJson>().toDomain()))

    override suspend fun getIncident(request: IncidentRef): Incident = ProtoMappers.incident(incidents.get(auth.caller(), request.ref))

    override suspend fun updateIncident(request: UpdateIncidentRequest): Incident {
        val m = request.patch
        val patch = DomainIncidentPatch(
            title = if (m.hasTitle()) m.title else null,
            description = if (m.hasDescription()) m.description else null,
            severity = m.severity.toDomain<Severity>(),
            status = m.status.toDomain<IncidentStatus>(),
            teamIds = m.teamIdsList.ifEmpty { null },
            commanderId = if (m.hasCommanderId()) m.commanderId else null,
            impactStartedAt = m.impactStartedAt.instant(m.hasImpactStartedAt()),
            impactEndedAt = m.impactEndedAt.instant(m.hasImpactEndedAt()),
            discoveredAt = m.discoveredAt.instant(m.hasDiscoveredAt()),
            labels = if (m.replaceLabels || m.labelsCount > 0) m.labelsMap else null,
            postmortemRequired = if (m.hasPostmortemRequired()) m.postmortemRequired else null,
            version = if (m.hasVersion()) m.version else null,
        )
        return ProtoMappers.incident(incidents.update(auth.caller(), request.ref, patch))
    }

    override suspend fun listTimeline(request: IncidentRef): TimelineEntries =
        incidents.timeline(auth.caller(), request.ref).map { it.toJson() }.itemsInto(TimelineEntries.newBuilder()).build()

    override suspend fun addTimelineEntry(request: AddTimelineEntryRequest): TimelineEntry =
        incidents.addEntry(auth.caller(), request.ref, request.text, at = request.at.instant(request.hasAt())).toJson().into(TimelineEntry.newBuilder()).build()

    override suspend fun savePostmortem(request: SavePostmortemRequest): Incident {
        if (!request.hasPostmortem()) throw Invalid("postmortem is required")
        return ProtoMappers.incident(incidents.savePostmortem(auth.caller(), request.ref, request.postmortem.decode<PostmortemJson>().toDomain()))
    }

    override suspend fun saveResolution(request: SaveResolutionRequest): Incident =
        ProtoMappers.incident(incidents.saveResolution(auth.caller(), request.ref, request.notes))

    override suspend fun saveRunbook(request: SaveRunbookRequest): Incident =
        ProtoMappers.incident(incidents.saveRunbook(auth.caller(), request.ref, request.title, request.body))
}

@GrpcService
class AlertGrpc(private val auth: Authenticator, private val alerts: Alerts, private val directory: Directory) : AlertServiceGrpcKt.AlertServiceCoroutineImplBase() {

    override suspend fun listAlerts(request: ListAlertsRequest): AlertPage {
        val p = auth.caller()
        return alerts.list(p, filter(request), if (request.hasCursor()) request.cursor else null, request.limit.orDefault(50))
            .let(ProtoMappers::alertPage)
    }

    override suspend fun countAlerts(request: ListAlertsRequest): AlertCount {
        val p = auth.caller()
        return AlertCount.newBuilder().setCount(alerts.count(p, filter(request))).build()
    }

    private suspend fun filter(request: ListAlertsRequest) = AlertFilter(
        statuses = request.statusList.mapNotNull { it.toDomain<AlertStatus>() }.toSet(),
        severities = request.severityList.mapNotNull { it.toDomain<Severity>() }.toSet(),
        teamIds = request.teamList.map { directory.team(it).id }.toSet(),
        query = if (request.hasQ()) request.q else null,
        from = request.from.instant(request.hasFrom()),
        to = request.to.instant(request.hasTo()),
    )

    override suspend fun ingestAlert(request: AlertSignal): IngestResult {
        val signal = request.decode<AlertSignalJson>().toDomain().let { it.copy(source = it.source.ifBlank { "api" }) }
        return alerts.ingest(auth.caller(), signal).toJson().into(IngestResult.newBuilder()).build()
    }

    override suspend fun getAlert(request: IdRequest): Alert = ProtoMappers.alert(alerts.get(auth.caller(), request.id))

    override suspend fun acknowledgeAlert(request: IdRequest): Alert = ProtoMappers.alert(alerts.acknowledge(auth.caller(), request.id))

    override suspend fun resolveAlert(request: AlertTextRequest): Alert = ProtoMappers.alert(alerts.resolve(auth.caller(), request.id, request.text))

    override suspend fun addAlertUpdate(request: AlertTextRequest): Alert = ProtoMappers.alert(alerts.addUpdate(auth.caller(), request.id, request.text))

    override suspend fun linkAlert(request: LinkAlertRequest): Alert = ProtoMappers.alert(alerts.linkIncident(auth.caller(), request.id, request.incident))
}

@GrpcService
class ReportGrpc(private val auth: Authenticator, private val reports: Reports) : ReportServiceGrpcKt.ReportServiceCoroutineImplBase() {
    override suspend fun getReport(request: ReportRequest): Report {
        val to = request.to.instant(request.hasTo()) ?: Instant.now()
        val from = request.from.instant(request.hasFrom()) ?: to.minus(30, ChronoUnit.DAYS)
        val query = ReportQuery(request.teamList, from, to, request.severityList.mapNotNull { it.toDomain<Severity>() })
        return ProtoMappers.report(reports.report(auth.caller(), query))
    }
}

@GrpcService
class PolicyGrpc(private val auth: Authenticator, private val policy: DomainPolicy, private val directory: Directory) : PolicyServiceGrpcKt.PolicyServiceCoroutineImplBase() {

    override suspend fun getSettings(request: GetSettingsRequest): SettingsView {
        Access.requireRead(auth.caller())
        val scope = request.scope.toDomain<Scope>() ?: Scope.ORG
        val id = when (scope) {
            Scope.ORG -> ORG_ID
            Scope.PROJECT -> directory.project(request.scopeId).id
            Scope.TEAM -> directory.team(request.scopeId).id
        }
        return SettingsViewData(policy.schema().map { it.toJson() }, policy.effectiveAt(scope, id).map { it.toJson() }, policy.raw(scope, id).map { it.toJson() }).into(SettingsView.newBuilder()).build()
    }

    override suspend fun setSetting(request: SetSettingRequest): SettingValue {
        val scope = request.scope.toDomain<Scope>() ?: throw Invalid("scope is required")
        val enforcement = request.enforcement.toDomain<Enforcement>() ?: Enforcement.NONE
        return policy.set(auth.caller(), scope, request.scopeId.ifBlank { ORG_ID }, request.key, request.value, enforcement)
            .toJson().into(SettingValue.newBuilder()).build()
    }

    override suspend fun clearSetting(request: ClearSettingRequest): Empty {
        val scope = request.scope.toDomain<Scope>() ?: throw Invalid("scope is required")
        if (request.key.isBlank()) throw Invalid("key is required")
        policy.clear(auth.caller(), scope, request.scopeId.ifBlank { ORG_ID }, request.key)
        return EMPTY
    }

    override suspend fun listChangeRequests(request: ListChangeRequestsRequest): ChangeRequests {
        Access.requireRead(auth.caller())
        return policy.changeRequests(request.status.toDomain<ChangeRequestStatus>()).map { it.toJson() }.itemsInto(ChangeRequests.newBuilder()).build()
    }

    override suspend fun requestChange(request: RequestChangeRequest): ChangeRequest {
        val scope = request.scope.toDomain<Scope>() ?: throw Invalid("scope is required")
        return policy.requestChange(auth.caller(), scope, request.scopeId.ifBlank { ORG_ID }, request.key, request.value, request.reason)
            .toJson().into(ChangeRequest.newBuilder()).build()
    }

    override suspend fun decideChange(request: DecideChangeRequest): ChangeRequest =
        policy.decide(auth.caller(), request.id, request.approve, request.note).toJson().into(ChangeRequest.newBuilder()).build()
}

@GrpcService
class AgentGrpc(private val auth: Authenticator, private val agents: Agents, private val llm: LlmSettings, private val mcp: McpServers) : AgentServiceGrpcKt.AgentServiceCoroutineImplBase() {

    override suspend fun listAgents(request: Empty): AgentConfigs = agents.list(auth.caller()).map { it.toJson() }.itemsInto(AgentConfigs.newBuilder()).build()

    override suspend fun listEligibleAgents(request: EligibleAgentsRequest): AgentConfigs {
        Access.requireRead(auth.caller())
        val action = request.action.toDomain<AgentAction>() ?: throw Invalid("action is required")
        return agents.eligible(action).map { it.toJson() }.itemsInto(AgentConfigs.newBuilder()).build()
    }

    override suspend fun getAgent(request: IdRequest): AgentConfig = agents.get(auth.caller(), request.id).toJson().into(AgentConfig.newBuilder()).build()

    override suspend fun createAgent(request: AgentInput): AgentCredentials =
        agents.create(auth.caller(), request.decode<AgentInputJson>().toDomain()).toJson().into(AgentCredentials.newBuilder()).build()

    override suspend fun updateAgent(request: UpdateAgentRequest): AgentConfig =
        agents.update(auth.caller(), request.id, request.agent.decode<AgentInputJson>().toDomain()).toJson().into(AgentConfig.newBuilder()).build()

    override suspend fun deleteAgent(request: IdRequest): Empty = EMPTY.also { agents.delete(auth.caller(), request.id) }

    override suspend fun rotateAgentCredentials(request: IdRequest): AgentCredentials =
        agents.rotateCredentials(auth.caller(), request.id).toJson().into(AgentCredentials.newBuilder()).build()

    override suspend fun getLlm(request: Empty): LlmView = llm.llm(auth.caller()).toJson().into(LlmView.newBuilder()).build()

    override suspend fun updateLlm(request: LlmInput): LlmView {
        val input = request.decode<LlmInputJson>().toDomain().copy(
            headers = request.headersMap.takeIf { request.replaceHeaders },
            tokenParams = request.tokenParamsMap.takeIf { request.replaceTokenParams },
        )
        return llm.updateLlm(auth.caller(), input).toJson().into(LlmView.newBuilder()).build()
    }

    override suspend fun listMcpServers(request: Empty): McpServerViews = mcp.mcpServers(auth.caller()).map { it.toJson() }.itemsInto(McpServerViews.newBuilder()).build()

    override suspend fun saveMcpServer(request: SaveMcpServerRequest): McpServerView =
        mcp.saveMcpServer(auth.caller(), request.id.orNull(), request.decode<McpServerInputJson>().toDomain()).toJson().into(McpServerView.newBuilder()).build()

    override suspend fun deleteMcpServer(request: IdRequest): Empty = EMPTY.also { mcp.deleteMcpServer(auth.caller(), request.id) }
}

@GrpcService
class AgentRunGrpc(private val auth: Authenticator, private val agents: DomainAgentRuns, private val incidents: Incidents) : AgentRunServiceGrpcKt.AgentRunServiceCoroutineImplBase() {

    override suspend fun listRuns(request: ListRunsRequest): AgentRuns {
        val p = auth.caller()
        val runs = when (request.subjectKind.toDomain<SubjectKind>()) {
            SubjectKind.INCIDENT -> agents.runsFor(p, incidents.get(p, request.subjectRef).id)
            SubjectKind.ALERT -> agents.runsFor(p, request.subjectRef)
            null -> agents.recentRuns(p, request.limit.orDefault(50))
        }
        return runs.map { it.toJson() }.itemsInto(AgentRuns.newBuilder()).build()
    }

    override suspend fun getRun(request: IdRequest): AgentRun = agents.run(auth.caller(), request.id).toJson().into(AgentRun.newBuilder()).build()

    override suspend fun startRun(request: StartRunRequest): AgentRun {
        val action = request.action.toDomain<AgentAction>() ?: throw Invalid("action is required")
        val kind = request.subjectKind.toDomain<SubjectKind>() ?: throw Invalid("subject_kind is required")
        val agentId = if (request.hasAgentId()) request.agentId else null
        return agents.trigger(auth.caller(), action, kind, request.subjectRef, agentId, request.prompt).toJson().into(AgentRun.newBuilder()).build()
    }

    override suspend fun cancelRun(request: IdRequest): AgentRun = agents.cancel(auth.caller(), request.id).toJson().into(AgentRun.newBuilder()).build()

    override suspend fun claimRuns(request: ClaimRunsRequest): ClaimedRuns =
        agents.claim(auth.caller(), request.limit.orDefault(5)).map { it.toJson() }.itemsInto(ClaimedRuns.newBuilder()).build()

    override suspend fun reportProgress(request: RunProgressRequest): AgentRun =
        agents.progress(auth.caller(), request.id, request.text).toJson().into(AgentRun.newBuilder()).build()

    override suspend fun completeRun(request: CompleteRunRequest): AgentRun =
        agents.complete(auth.caller(), request.id, request.success, request.output, request.error).toJson().into(AgentRun.newBuilder()).build()

    override suspend fun approveRun(request: IdRequest): AgentRun = agents.approve(auth.caller(), request.id).toJson().into(AgentRun.newBuilder()).build()

    override suspend fun rejectRun(request: RejectRunRequest): AgentRun =
        agents.reject(auth.caller(), request.id, request.reason).toJson().into(AgentRun.newBuilder()).build()
}

@Serializable private data class AuditStatusView(
    val schema: String, val instance: String, val reads: Boolean, val accepted: Long, val dropped: Long, val sinks: List<SinkStatsView>,
)

@Serializable private data class SinkStatsView(val name: String, val delivered: Long, val failures: Long, val dropped: Long, val pending: Long, val lastError: String?)

@GrpcService
class AuditGrpc(private val auth: Authenticator, private val auditLog: AuditLog, registry: MeterRegistry) : AuditServiceGrpcKt.AuditServiceCoroutineImplBase() {
    init {
        Gauge.builder("mayday.audit.accepted", auditLog) { it.stats().accepted.toDouble() }.register(registry)
        Gauge.builder("mayday.audit.dropped", auditLog) { it.stats().securityDropped.toDouble() }.tag("lane", "security").register(registry)
        Gauge.builder("mayday.audit.dropped", auditLog) { it.stats().readsDropped.toDouble() }.tag("lane", "reads").register(registry)
        auditLog.stats().sinks.forEach { s ->
            fun sink(metric: String, f: (SinkStats) -> Long) = Gauge.builder(metric, auditLog) { a -> f(a.stats().sinks.first { it.name == s.name }).toDouble() }
                .tag("sink", s.name).register(registry)
            sink("mayday.audit.sink.delivered") { it.delivered }
            sink("mayday.audit.sink.failures") { it.failures }
            sink("mayday.audit.sink.dropped") { it.dropped }
            sink("mayday.audit.sink.pending") { it.pending }
        }
    }

    override suspend fun getAuditStatus(request: Empty): AuditStatus {
        Access.requireAdmin(auth.caller())
        val s = auditLog.stats()
        return AuditStatusView(AUDIT_SCHEMA, auditLog.instance, auditLog.reads, s.accepted, s.dropped, s.sinks.map { SinkStatsView(it.name, it.delivered, it.failures, it.dropped, it.pending, it.lastError) })
            .into(AuditStatus.newBuilder()).build()
    }
}

/**
 * Live domain events. One bus listener converts each event to protobuf once and hands it to the streams that want it, on one
 * fan-out coroutine, so a publisher never waits for thousands of streams. Each stream has a bounded buffer: when a slow client lets
 * it fill, the buffer is emptied and the client gets one `events.resync`, so it reloads instead of missing events silently.
 * Each ping checks the credentials again: an expired session, a disabled user or a revoked token ends the stream within one ping.
 */
@GrpcService
class EventGrpc(
    private val auth: Authenticator,
    events: EventBus,
    props: GrpcApiProperties,
    registry: MeterRegistry,
) : EventServiceGrpcKt.EventServiceCoroutineImplBase(), DisposableBean {
    private val perPrincipal = props.maxStreamsPerPrincipal
    private val pingMillis = props.livePingInterval.toMillis()
    private val byPrincipal = java.util.concurrent.ConcurrentHashMap<String, AtomicInteger>()
    private val sinks: MutableSet<Sink> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    private val queue = Channel<DomainEvent>(QUEUE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val busSubscription: AutoCloseable

    /** What one stream wants (see SubscribeRequest). The filter saves work; it is not an access rule. */
    private class Sink(request: SubscribeRequest) {
        private val exact = request.typesList.filterNot { it.endsWith("*") }.toSet()
        private val prefixes = request.typesList.filter { it.endsWith("*") }.map { it.dropLast(1) }
        private val subjects = request.subjectIdsList.toSet()
        private val all = exact.isEmpty() && prefixes.isEmpty() && subjects.isEmpty()
        val channel = Channel<Event>(BUFFER)
        val overflow = java.util.concurrent.atomic.AtomicBoolean()

        fun wants(e: DomainEvent) = all || e.type == EventBus.RESYNC || e.type in exact || prefixes.any { e.type.startsWith(it) } ||
            (subjects.isNotEmpty() && (e.subjectId in subjects || e.data["subjectId"] in subjects))

        fun offer(e: Event) { if (!channel.trySend(e).isSuccess) overflow.set(true) }
    }

    init {
        Gauge.builder("mayday.live.connections", sinks) { it.size.toDouble() }.register(registry)
        busSubscription = events.subscribe { e ->
            // The fan-out queue is full: drop the event and make every stream resync.
            if (!queue.trySend(e).isSuccess) sinks.forEach { it.overflow.set(true) }
        }
        scope.launch {
            for (e in queue) {
                var message: Event? = null
                for (sink in sinks) if (sink.wants(e)) sink.offer(message ?: ProtoMappers.event(e).also { message = it })
            }
        }
    }

    override fun destroy() {
        busSubscription.close()
        scope.cancel()
    }

    override fun subscribe(request: SubscribeRequest): Flow<Event> = flow {
        val credentials = Grpc.CREDENTIALS.get() ?: Credentials(null, null)
        val caller = auth.caller()
        Access.requireRead(caller)
        val mine = byPrincipal.computeIfAbsent(caller.actor.id) { AtomicInteger() }
        if (mine.incrementAndGet() > perPrincipal) {
            mine.decrementAndGet()
            throw ResourceExhausted("Too many open live streams for one user. Close some tabs.")
        }
        val sink = Sink(request)
        sinks += sink
        try {
            emit(ping())
            val events = sink.channel.receiveAsFlow().map { e ->
                if (sink.overflow.getAndSet(false)) {
                    while (sink.channel.tryReceive().isSuccess) Unit
                    RESYNC_EVENT
                } else e
            }
            emitAll(merge(events, heartbeat(credentials)))
        } finally {
            sinks -= sink
            if (mine.decrementAndGet() <= 0) byPrincipal.remove(caller.actor.id, mine)
        }
    }

    private fun heartbeat(credentials: Credentials): Flow<Event> = flow {
        while (true) {
            delay(pingMillis)
            Access.requireRead(auth.principal(credentials.authorization, credentials.cookie))
            emit(ping())
        }
    }

    private fun ping() = ProtoMappers.event(DomainEvent("ping", "", Instant.now()))

    companion object {
        const val BUFFER = 256
        private const val QUEUE = 8192
        private val RESYNC_EVENT: Event = Event.newBuilder().setType(EventBus.RESYNC).build()
    }
}

@GrpcService
class RunbookGrpc(private val auth: Authenticator, private val runbooks: Runbooks) : RunbookServiceGrpcKt.RunbookServiceCoroutineImplBase() {

    override suspend fun listRunbooks(request: ListRunbooksRequest): AgentRunbooks =
        runbooks.list(auth.caller(), request.teamId).map { it.toJson() }.itemsInto(AgentRunbooks.newBuilder()).build()

    override suspend fun getRunbook(request: IdRequest): AgentRunbook = runbooks.get(auth.caller(), request.id).toJson().into(AgentRunbook.newBuilder()).build()

    override suspend fun saveRunbook(request: SaveAgentRunbookRequest): AgentRunbook {
        val input = request.decode<RunbookInputJson>().toDomain()
        val rb = if (request.id.isBlank()) runbooks.create(auth.caller(), input)
        else runbooks.update(auth.caller(), request.id, input, if (request.hasVersion()) request.version else null)
        return rb.toJson().into(AgentRunbook.newBuilder()).build()
    }

    override suspend fun approveRunbook(request: ApproveRunbookRequest): AgentRunbook =
        runbooks.approve(auth.caller(), request.id, request.version).toJson().into(AgentRunbook.newBuilder()).build()

    override suspend fun revokeRunbook(request: IdRequest): AgentRunbook = runbooks.revoke(auth.caller(), request.id).toJson().into(AgentRunbook.newBuilder()).build()
}
