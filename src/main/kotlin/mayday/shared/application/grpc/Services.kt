package mayday.shared.application.grpc

import com.google.protobuf.Empty
import com.google.protobuf.Timestamp
import io.micrometer.core.instrument.Gauge
import io.micrometer.core.instrument.MeterRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import mayday.MaydayProperties
import mayday.agents.domain.model.AgentAction
import mayday.agents.domain.model.SubjectKind
import mayday.agents.domain.primary.AgentInvocation
import mayday.agents.domain.primary.Agents
import mayday.agents.domain.primary.LlmSettings
import mayday.agents.domain.primary.McpServers
import mayday.agents.domain.primary.RunQueries
import mayday.alerting.domain.model.AlertFilter
import mayday.alerting.domain.model.AlertStatus
import mayday.alerting.domain.primary.AlertDefinitions
import mayday.alerting.domain.primary.AlertQueries
import mayday.alerting.domain.primary.Alerts
import mayday.api.v1.ActivityEntries
import mayday.api.v1.AddTimelineEntryRequest
import mayday.api.v1.AgentConfig
import mayday.api.v1.AgentConfigs
import mayday.api.v1.AgentCredentials
import mayday.api.v1.AgentInput
import mayday.api.v1.AgentRun
import mayday.api.v1.AgentRunServiceGrpcKt
import mayday.api.v1.AgentRunbook
import mayday.api.v1.AgentRunbooks
import mayday.api.v1.AgentRuns
import mayday.api.v1.AgentServiceGrpcKt
import mayday.api.v1.Alert
import mayday.api.v1.AlertCount
import mayday.api.v1.AlertPage
import mayday.api.v1.AlertServiceGrpcKt
import mayday.api.v1.AlertSignal
import mayday.api.v1.AlertTextRequest
import mayday.api.v1.ApproveRunbookRequest
import mayday.api.v1.AuditServiceGrpcKt
import mayday.api.v1.AuditStatus
import mayday.api.v1.AuthConfig
import mayday.api.v1.AuthServiceGrpcKt
import mayday.api.v1.ChangeRequest
import mayday.api.v1.ChangeRequests
import mayday.api.v1.ClaimRunsRequest
import mayday.api.v1.ClaimedRuns
import mayday.api.v1.ClearSettingRequest
import mayday.api.v1.CompleteRunRequest
import mayday.api.v1.CreateOverrideRequest
import mayday.api.v1.CreateUserRequest
import mayday.api.v1.DecideChangeRequest
import mayday.api.v1.DeclareIncidentRequest
import mayday.api.v1.DirectoryServiceGrpcKt
import mayday.api.v1.EligibleAgentsRequest
import mayday.api.v1.Escalation
import mayday.api.v1.EscalationPolicies
import mayday.api.v1.EscalationPolicy
import mayday.api.v1.EscalationServiceGrpcKt
import mayday.api.v1.Event
import mayday.api.v1.EventServiceGrpcKt
import mayday.api.v1.GetOnCallRequest
import mayday.api.v1.GetSettingsRequest
import mayday.api.v1.HistoryServiceGrpcKt
import mayday.api.v1.IdRequest
import mayday.api.v1.Incident
import mayday.api.v1.IncidentPage
import mayday.api.v1.IncidentRef
import mayday.api.v1.IncidentServiceGrpcKt
import mayday.api.v1.IngestResult
import mayday.api.v1.LinkAlertRequest
import mayday.api.v1.ListAlertDefinitionsRequest
import mayday.api.v1.ListAlertsRequest
import mayday.api.v1.ListChangeRequestsRequest
import mayday.api.v1.ListEscalationPoliciesRequest
import mayday.api.v1.ListIncidentsRequest
import mayday.api.v1.ListRunbooksRequest
import mayday.api.v1.ListRunsRequest
import mayday.api.v1.ListSchedulesRequest
import mayday.api.v1.ListUsersRequest
import mayday.api.v1.LlmInput
import mayday.api.v1.LlmView
import mayday.api.v1.McpServerView
import mayday.api.v1.McpServerViews
import mayday.api.v1.Me
import mayday.api.v1.OnCallServiceGrpcKt
import mayday.api.v1.OnCalls
import mayday.api.v1.PolicyServiceGrpcKt
import mayday.api.v1.Project
import mayday.api.v1.Projects
import mayday.api.v1.RejectRunRequest
import mayday.api.v1.Report
import mayday.api.v1.ReportActivityRequest
import mayday.api.v1.ReportRequest
import mayday.api.v1.ReportServiceGrpcKt
import mayday.api.v1.RequestChangeRequest
import mayday.api.v1.RunProgressRequest
import mayday.api.v1.RunbookAutonomy
import mayday.api.v1.RunbookServiceGrpcKt
import mayday.api.v1.SaveAgentRunbookRequest
import mayday.api.v1.SaveAlertDefinitionRequest
import mayday.api.v1.SaveEscalationPolicyRequest
import mayday.api.v1.SaveMcpServerRequest
import mayday.api.v1.SavePostmortemRequest
import mayday.api.v1.SaveProjectRequest
import mayday.api.v1.SaveResolutionRequest
import mayday.api.v1.SaveScheduleRequest
import mayday.api.v1.SaveTeamRequest
import mayday.api.v1.Schedule
import mayday.api.v1.ScheduleOverride
import mayday.api.v1.ScheduleOverrides
import mayday.api.v1.SchedulePeriods
import mayday.api.v1.Schedules
import mayday.api.v1.SetAgentAdminRequest
import mayday.api.v1.SetSettingRequest
import mayday.api.v1.SetTeamMemberRequest
import mayday.api.v1.SettingValue
import mayday.api.v1.SettingsView
import mayday.api.v1.StartRunRequest
import mayday.api.v1.SubjectRef
import mayday.api.v1.SubscribeRequest
import mayday.api.v1.Team
import mayday.api.v1.TeamMembers
import mayday.api.v1.Teams
import mayday.api.v1.TimelineEntries
import mayday.api.v1.TimelineEntry
import mayday.api.v1.UpdateAgentRequest
import mayday.api.v1.UpdateIncidentRequest
import mayday.api.v1.UpdateUserRequest
import mayday.api.v1.User
import mayday.api.v1.UserPage
import mayday.api.v1.UserServiceGrpcKt
import mayday.api.v1.WhoAmIResponse
import mayday.api.v1.WindowRequest
import mayday.audit.domain.model.AUDIT_SCHEMA
import mayday.audit.domain.model.SinkStats
import mayday.audit.domain.primary.AuditHealth
import mayday.history.domain.model.ActivityKind
import mayday.history.domain.model.Subject
import mayday.history.domain.model.SubjectType
import mayday.history.domain.primary.History
import mayday.incidents.domain.model.IncidentFilter
import mayday.incidents.domain.model.IncidentStatus
import mayday.incidents.domain.model.ReportQuery
import mayday.incidents.domain.primary.IncidentQueries
import mayday.incidents.domain.primary.Incidents
import mayday.incidents.domain.primary.Reports
import mayday.oncall.domain.primary.EscalationQueries
import mayday.oncall.domain.primary.Escalations
import mayday.oncall.domain.primary.OnCallSchedules
import mayday.oncall.domain.primary.ScheduleQueries
import mayday.organization.domain.model.OrgRole
import mayday.organization.domain.model.TeamRole
import mayday.organization.domain.model.TokenScope
import mayday.organization.domain.primary.Identity
import mayday.organization.domain.primary.Organization
import mayday.organization.domain.primary.Provisioning
import mayday.organization.domain.services.CallerToken
import mayday.organization.domain.services.CanRead
import mayday.organization.domain.services.IsAdmin
import mayday.organization.domain.services.caller
import mayday.policy.domain.model.ChangeRequestStatus
import mayday.policy.domain.model.Enforcement
import mayday.policy.domain.model.Scope
import mayday.runbooks.domain.model.Runbook
import mayday.runbooks.domain.primary.RunbookQueries
import mayday.runbooks.domain.primary.Runbooks
import mayday.shared.application.byRef
import mayday.shared.application.idOf
import mayday.shared.domain.model.DomainEvent
import mayday.shared.domain.model.Forbidden
import mayday.shared.domain.model.Ids
import mayday.shared.domain.model.Invalid
import mayday.shared.domain.model.ResourceExhausted
import mayday.shared.domain.model.Severity
import mayday.shared.domain.secondary.EventBus
import mayday.shared.infrastructure.json.AgentInputJson
import mayday.shared.infrastructure.json.AlertDefinitionInputJson
import mayday.shared.infrastructure.json.AlertSignalJson
import mayday.shared.infrastructure.json.EffectiveSettingJson
import mayday.shared.infrastructure.json.EscalationPolicyInputJson
import mayday.shared.infrastructure.json.LlmInputJson
import mayday.shared.infrastructure.json.McpServerInputJson
import mayday.shared.infrastructure.json.NewIncidentJson
import mayday.shared.infrastructure.json.OverrideInputJson
import mayday.shared.infrastructure.json.PostmortemJson
import mayday.shared.infrastructure.json.RunbookInputJson
import mayday.shared.infrastructure.json.RunbookJson
import mayday.shared.infrastructure.json.ScheduleInputJson
import mayday.shared.infrastructure.json.ScheduleJson
import mayday.shared.infrastructure.json.ScheduleOverrideJson
import mayday.shared.infrastructure.json.SettingDefJson
import mayday.shared.infrastructure.json.SettingValueJson
import mayday.shared.infrastructure.json.UserJson
import mayday.shared.infrastructure.json.toActivityJson
import mayday.shared.infrastructure.json.toDomain
import mayday.shared.infrastructure.json.toJson
import org.springframework.beans.factory.DisposableBean
import org.springframework.beans.factory.ObjectProvider
import org.springframework.boot.security.oauth2.server.resource.autoconfigure.OAuth2ResourceServerProperties
import org.springframework.grpc.server.service.GrpcService
import org.springframework.security.core.context.SecurityContextHolder
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.milliseconds
import mayday.agents.domain.primary.AgentRuns as DomainAgentRuns
import mayday.api.v1.ActivityEntry as ActivityEntryProto
import mayday.api.v1.AlertDefinition as AlertDefinitionProto
import mayday.api.v1.AlertDefinitions as AlertDefinitionsProto
import mayday.incidents.domain.model.IncidentPatch as DomainIncidentPatch
import mayday.oncall.domain.model.Schedule as DomainSchedule
import mayday.oncall.domain.model.ScheduleOverride as DomainOverride
import mayday.policy.domain.primary.Policy as DomainPolicy

private val EMPTY: Empty = Empty.getDefaultInstance()

/** Scopes the web interface asks the identity provider for. */
private const val WEB_SCOPE = "openid profile email mayday.read mayday.write mayday.admin"

private fun Int.orDefault(d: Int) = takeIf { it > 0 } ?: d

private fun Timestamp.instant(present: Boolean): Instant? = if (present) ProtoJson.instant(this) else null

private fun String.orNull() = takeIf { it.isNotBlank() }

@Serializable private data class MeView(
    val user: UserJson,
    val actorKind: String,
    val scopes: Set<TokenScope>,
    val agentReady: Boolean,
    val traceUrlTemplate: String,
    val agentAdminOrgAllowed: Boolean,
    val canWrite: Boolean,
    val canAdminister: Boolean,
)

@Serializable private data class SettingsViewData(
    val schema: List<SettingDefJson>,
    val effective: List<EffectiveSettingJson>,
    val raw: List<SettingValueJson>,
)

@GrpcService
class AuthGrpc(
    private val agents: Agents,
    private val identity: Identity,
    private val props: GrpcApiProperties,
    private val mayday: MaydayProperties,
    private val resourceServer: ObjectProvider<OAuth2ResourceServerProperties>,
) : AuthServiceGrpcKt.AuthServiceCoroutineImplBase() {
    override suspend fun getAuthConfig(request: Empty): AuthConfig =
        AuthConfig
            .newBuilder()
            .setIssuer(
                resourceServer.ifAvailable
                    ?.jwt
                    ?.issuerUri
                    .orEmpty(),
            ).setClientId(mayday.webClientId)
            .setScope(WEB_SCOPE)
            .build()

    override suspend fun getMe(request: Empty): Me {
        val p = caller()
        val u = p.user ?: throw Forbidden("Agent identities have no profile; use WhoAmI")
        val can = identity.permissions()
        return MeView(
            u.toJson(),
            p.actor.kind.name,
            p.scopes,
            agents.internalReady(),
            props.traceUrlTemplate.trim(),
            identity.agentAdminOrgAllowed(),
            can.write,
            can.administer,
        ).into(Me.newBuilder()).build()
    }

    override suspend fun whoAmI(request: Empty): WhoAmIResponse {
        val p = caller()
        return WhoAmIResponse
            .newBuilder()
            .setActor(p.actor.name)
            .setKind(p.actor.kind.name)
            .setRole(p.role.name)
            .setOnBehalfOf(p.user?.email ?: "")
            .setScopes(p.scopes.joinToString(" "))
            .build()
    }
}

@GrpcService
class UserGrpc(
    private val identity: Identity,
) : UserServiceGrpcKt.UserServiceCoroutineImplBase() {
    @CanRead
    override suspend fun listUsers(request: ListUsersRequest): UserPage {
        if (request.idsCount >
            0
        ) {
            return UserPage
                .newBuilder()
                .addAllItems(
                    identity.byIds(Ids.of(request.idsList, "user id")).map { it.toJson().into(User.newBuilder()).build() },
                ).build()
        }
        val q = if (request.hasQ()) request.q else null
        val cursor = if (request.hasCursor()) request.cursor else null
        return identity.list(q, cursor, request.limit.orDefault(50)).let { page ->
            UserPage
                .newBuilder()
                .addAllItems(page.items.map { it.toJson().into(User.newBuilder()).build() })
                .also { b ->
                    page.nextCursor?.let { b.setNextCursor(it) }
                }.build()
        }
    }

    override suspend fun createUser(request: CreateUserRequest): User =
        identity
            .createUser(
                request.email,
                request.name,
                request.role.toDomain<OrgRole>() ?: OrgRole.MEMBER,
            ).toJson()
            .into(User.newBuilder())
            .build()

    override suspend fun updateUser(request: UpdateUserRequest): User =
        identity
            .updateUser(
                Ids.of(request.id, "user id"),
                name = if (request.hasName()) request.name else null,
                role = request.role.toDomain<OrgRole>(),
                teamsUpdate =
                    if (request.replaceTeams) {
                        request.teamsMap.entries.associate {
                            Ids.of(it.key, "team id") to
                                (it.value.toDomain<TeamRole>() ?: throw Invalid("Team role is required"))
                        }
                    } else {
                        null
                    },
                projectAdmin = if (request.replaceProjectAdmin) Ids.of(request.projectAdminList, "project id").toSet() else null,
                disabled = if (request.hasDisabled()) request.disabled else null,
            ).toJson()
            .into(User.newBuilder())
            .build()

    override suspend fun setAgentAdmin(request: SetAgentAdminRequest): User =
        identity
            .setAgentAdmin(request.allow)
            .toJson()
            .into(User.newBuilder())
            .build()
}

@GrpcService
class DirectoryGrpc(
    private val identity: Identity,
    private val provisioning: Provisioning,
    private val directory: Organization,
) : DirectoryServiceGrpcKt.DirectoryServiceCoroutineImplBase() {
    @CanRead
    override suspend fun listProjects(request: Empty): Projects =
        directory
            .projects()
            .map { it.toJson() }
            .itemsInto(Projects.newBuilder())
            .build()

    @IsAdmin
    override suspend fun createProject(request: SaveProjectRequest): Project =
        directory
            .createProject(
                request.name,
                request.description,
            ).toJson()
            .into(Project.newBuilder())
            .build()

    @IsAdmin
    override suspend fun updateProject(request: SaveProjectRequest): Project =
        directory
            .updateProject(Ids.of(request.id, "project id"), request.name, request.description)
            .toJson()
            .into(Project.newBuilder())
            .build()

    @IsAdmin
    override suspend fun deleteProject(request: IdRequest): Empty = EMPTY.also { directory.deleteProject(Ids.of(request.id, "project id")) }

    @CanRead
    override suspend fun listTeams(request: Empty): Teams =
        directory
            .teams()
            .map { it.toJson(identity.permissions(it)) }
            .itemsInto(Teams.newBuilder())
            .build()

    @IsAdmin
    override suspend fun createTeam(request: SaveTeamRequest): Team {
        val project = Ids.ofOrNull(request.projectId, "project id")
        val created =
            directory.createTeam(
                request.name,
                if (request.hasAlertLabel()) request.alertLabel else null,
                project,
                request.description,
            )
        val team = if (request.replaceGroups) linkGroups(created.id, request) else created
        return team.toJson(identity.permissions(team)).into(Team.newBuilder()).build()
    }

    @IsAdmin
    override suspend fun updateTeam(request: SaveTeamRequest): Team {
        val updated =
            directory.updateTeam(
                Ids.of(request.id, "team id"),
                request.name,
                Ids.ofOrNull(request.projectId, "project id"),
                request.description,
                keepProject = !request.hasProjectId(),
            )
        val team = if (request.replaceGroups) linkGroups(updated.id, request) else updated
        return team.toJson(identity.permissions(team)).into(Team.newBuilder()).build()
    }

    private suspend fun linkGroups(
        id: UUID,
        request: SaveTeamRequest,
    ) = provisioning.linkTeam(id, request.memberGroupsList.toSet(), request.ownerGroupsList.toSet())

    @IsAdmin
    override suspend fun deleteTeam(request: IdRequest): Empty = EMPTY.also { directory.deleteTeam(Ids.of(request.id, "team id")) }

    override suspend fun listTeamMembers(request: IdRequest): TeamMembers =
        identity
            .teamMembers(Ids.of(request.id, "team id"))
            .map { it.toJson() }
            .itemsInto(TeamMembers.newBuilder())
            .build()

    override suspend fun setTeamMember(request: SetTeamMemberRequest): Empty =
        EMPTY.also {
            identity.setTeamMember(Ids.of(request.teamId, "team id"), Ids.of(request.userId, "user id"), request.role.toDomain<TeamRole>())
        }
}

@GrpcService
class OnCallGrpc(
    private val onCall: OnCallSchedules,
    private val queries: ScheduleQueries,
) : OnCallServiceGrpcKt.OnCallServiceCoroutineImplBase() {
    override suspend fun listSchedules(request: ListSchedulesRequest): Schedules =
        schedules(queries.schedules(Ids.ofOrNull(request.teamId, "team id")))
            .itemsInto(Schedules.newBuilder())
            .build()

    private suspend fun schedules(list: List<DomainSchedule>): List<ScheduleJson> {
        val can = onCall.permissions(list)
        return list.map { it.toJson(can[it.id]) }
    }

    private suspend fun schedule(s: DomainSchedule): Schedule = schedules(listOf(s)).single().into(Schedule.newBuilder()).build()

    private suspend fun overrides(list: List<DomainOverride>): List<ScheduleOverrideJson> {
        val removable = onCall.removable(list)
        return list.map { it.toJson(canRemove = it.id in removable) }
    }

    override suspend fun getSchedule(request: IdRequest): Schedule = schedule(queries.schedule(Ids.of(request.id, "schedule id")))

    override suspend fun createSchedule(request: SaveScheduleRequest): Schedule =
        schedule(onCall.create(request.decode<ScheduleInputJson>().toDomain()))

    override suspend fun updateSchedule(request: SaveScheduleRequest): Schedule =
        schedule(
            onCall.update(
                Ids.of(request.id, "schedule id"),
                request.decode<ScheduleInputJson>().toDomain(),
                if (request.hasVersion()) request.version else null,
            ),
        )

    override suspend fun deleteSchedule(request: IdRequest): Empty = EMPTY.also { onCall.delete(Ids.of(request.id, "schedule id")) }

    override suspend fun listOverrides(request: WindowRequest): ScheduleOverrides =
        overrides(queries.overrides(Ids.of(request.scheduleId, "schedule id"), from(request), to(request)))
            .itemsInto(ScheduleOverrides.newBuilder())
            .build()

    override suspend fun createOverride(request: CreateOverrideRequest): ScheduleOverride =
        overrides(listOf(onCall.createOverride(request.decode<OverrideInputJson>().toDomain())))
            .single()
            .into(ScheduleOverride.newBuilder())
            .build()

    override suspend fun deleteOverride(request: IdRequest): Empty = EMPTY.also { onCall.deleteOverride(Ids.of(request.id, "override id")) }

    override suspend fun listPeriods(request: WindowRequest): SchedulePeriods =
        onCall
            .periods(Ids.of(request.scheduleId, "schedule id"), from(request), to(request))
            .map { it.toJson() }
            .itemsInto(SchedulePeriods.newBuilder())
            .build()

    override suspend fun getOnCall(request: GetOnCallRequest): OnCalls =
        onCall
            .onCall(Ids.of(request.teamIdsList, "team id"), request.at.instant(request.hasAt()))
            .map { it.toJson() }
            .itemsInto(OnCalls.newBuilder())
            .build()

    private fun from(r: WindowRequest) = r.from.instant(r.hasFrom()) ?: throw Invalid("'from' is required")

    private fun to(r: WindowRequest) = r.to.instant(r.hasTo()) ?: throw Invalid("'to' is required")
}

@GrpcService
class EscalationGrpc(
    private val escalation: Escalations,
    private val queries: EscalationQueries,
) : EscalationServiceGrpcKt.EscalationServiceCoroutineImplBase() {
    override suspend fun listPolicies(request: ListEscalationPoliciesRequest): EscalationPolicies =
        queries
            .policies(Ids.of(request.teamId, "team id"))
            .map { it.toJson() }
            .itemsInto(EscalationPolicies.newBuilder())
            .build()

    override suspend fun getPolicy(request: IdRequest): EscalationPolicy =
        queries
            .policy(Ids.of(request.id, "policy id"))
            .toJson()
            .into(EscalationPolicy.newBuilder())
            .build()

    override suspend fun createPolicy(request: SaveEscalationPolicyRequest): EscalationPolicy =
        escalation
            .create(request.decode<EscalationPolicyInputJson>().toDomain())
            .toJson()
            .into(EscalationPolicy.newBuilder())
            .build()

    override suspend fun updatePolicy(request: SaveEscalationPolicyRequest): EscalationPolicy =
        escalation
            .update(
                Ids.of(request.id, "policy id"),
                request.decode<EscalationPolicyInputJson>().toDomain(),
                if (request.hasVersion()) request.version else null,
            ).toJson()
            .into(EscalationPolicy.newBuilder())
            .build()

    override suspend fun deletePolicy(request: IdRequest): Empty = EMPTY.also { escalation.delete(Ids.of(request.id, "policy id")) }

    override suspend fun getEscalation(request: IdRequest): Escalation =
        queries
            .escalation(Ids.of(request.id, "escalation id"))
            .toJson()
            .into(Escalation.newBuilder())
            .build()

    override suspend fun escalateNow(request: IdRequest): Escalation =
        escalation
            .escalateNow(Ids.of(request.id, "escalation id"))
            .toJson()
            .into(Escalation.newBuilder())
            .build()
}

@GrpcService
class IncidentGrpc(
    private val incidents: Incidents,
    private val queries: IncidentQueries,
) : IncidentServiceGrpcKt.IncidentServiceCoroutineImplBase() {
    override suspend fun listIncidents(request: ListIncidentsRequest): IncidentPage {
        val p = caller()
        val filter =
            IncidentFilter(
                statuses =
                    if (request.open) {
                        IncidentStatus.entries.filter { it.open }.toSet()
                    } else {
                        request.statusList.mapNotNull { it.toDomain<IncidentStatus>() }.toSet()
                    },
                severities = request.severityList.mapNotNull { it.toDomain<Severity>() }.toSet(),
                teamIds = Ids.of(request.teamList, "team id").toSet(),
                query = if (request.hasQ()) request.q else null,
                from = request.from.instant(request.hasFrom()),
                to = request.to.instant(request.hasTo()),
            )
        return queries
            .list(filter, if (request.hasCursor()) request.cursor else null, request.limit.orDefault(50))
            .let(ProtoMappers::incidentPage)
    }

    override suspend fun declareIncident(request: DeclareIncidentRequest): Incident =
        ProtoMappers.incident(incidents.declare(request.decode<NewIncidentJson>().toDomain()))

    override suspend fun getIncident(request: IncidentRef): Incident = ProtoMappers.incident(queries.byRef(request.ref))

    override suspend fun updateIncident(request: UpdateIncidentRequest): Incident {
        val m = request.patch
        val patch =
            DomainIncidentPatch(
                title = if (m.hasTitle()) m.title else null,
                description = if (m.hasDescription()) m.description else null,
                severity = m.severity.toDomain<Severity>(),
                status = m.status.toDomain<IncidentStatus>(),
                teamIds = m.teamIdsList.ifEmpty { null }?.let { Ids.of(it, "team id") },
                commanderId = if (m.hasCommanderId()) Ids.of(m.commanderId, "commander id") else null,
                impactStartedAt = m.impactStartedAt.instant(m.hasImpactStartedAt()),
                impactEndedAt = m.impactEndedAt.instant(m.hasImpactEndedAt()),
                discoveredAt = m.discoveredAt.instant(m.hasDiscoveredAt()),
                labels = if (m.replaceLabels || m.labelsCount > 0) m.labelsMap else null,
                postmortemRequired = if (m.hasPostmortemRequired()) m.postmortemRequired else null,
                version = if (m.hasVersion()) m.version else null,
            )
        return ProtoMappers.incident(incidents.update(queries.idOf(request.ref), patch))
    }

    override suspend fun listTimeline(request: IncidentRef): TimelineEntries =
        queries
            .timeline(queries.idOf(request.ref))
            .map { it.toJson() }
            .itemsInto(TimelineEntries.newBuilder())
            .build()

    override suspend fun addTimelineEntry(request: AddTimelineEntryRequest): TimelineEntry =
        incidents
            .addEntry(
                queries.idOf(request.ref),
                request.text,
                at = request.at.instant(request.hasAt()),
            ).toJson()
            .into(TimelineEntry.newBuilder())
            .build()

    override suspend fun savePostmortem(request: SavePostmortemRequest): Incident {
        if (!request.hasPostmortem()) throw Invalid("postmortem is required")
        return ProtoMappers.incident(
            incidents.savePostmortem(queries.idOf(request.ref), request.postmortem.decode<PostmortemJson>().toDomain()),
        )
    }

    override suspend fun saveResolution(request: SaveResolutionRequest): Incident =
        ProtoMappers.incident(incidents.saveResolution(queries.idOf(request.ref), request.notes))
}

@GrpcService
class AlertGrpc(
    private val alerts: Alerts,
    private val queries: AlertQueries,
    private val incidents: IncidentQueries,
    private val definitions: AlertDefinitions,
) : AlertServiceGrpcKt.AlertServiceCoroutineImplBase() {
    override suspend fun listAlertDefinitions(request: ListAlertDefinitionsRequest): AlertDefinitionsProto =
        definitions
            .list(Ids.ofOrNull(request.team, "team id"))
            .map { it.toJson() }
            .itemsInto(AlertDefinitionsProto.newBuilder())
            .build()

    override suspend fun saveAlertDefinition(request: SaveAlertDefinitionRequest): AlertDefinitionProto {
        val input = request.decode<AlertDefinitionInputJson>().toDomain()
        val d =
            if (request.id.isBlank()) {
                definitions.create(
                    input,
                )
            } else {
                definitions.update(Ids.of(request.id, "alert definition id"), input, if (request.hasVersion()) request.version else null)
            }
        return d.toJson().into(AlertDefinitionProto.newBuilder()).build()
    }

    override suspend fun deleteAlertDefinition(request: IdRequest): Empty {
        definitions.delete(Ids.of(request.id, "alert definition id"))
        return Empty.getDefaultInstance()
    }

    override suspend fun listAlerts(request: ListAlertsRequest): AlertPage {
        val p = caller()
        return queries
            .list(filter(request), if (request.hasCursor()) request.cursor else null, request.limit.orDefault(50))
            .let(ProtoMappers::alertPage)
    }

    override suspend fun countAlerts(request: ListAlertsRequest): AlertCount {
        val p = caller()
        return AlertCount.newBuilder().setCount(queries.count(filter(request))).build()
    }

    private suspend fun filter(request: ListAlertsRequest) =
        AlertFilter(
            statuses = request.statusList.mapNotNull { it.toDomain<AlertStatus>() }.toSet(),
            severities = request.severityList.mapNotNull { it.toDomain<Severity>() }.toSet(),
            teamIds = Ids.of(request.teamList, "team id").toSet(),
            query = if (request.hasQ()) request.q else null,
            from = request.from.instant(request.hasFrom()),
            to = request.to.instant(request.hasTo()),
        )

    override suspend fun ingestAlert(request: AlertSignal): IngestResult {
        val signal = request.decode<AlertSignalJson>().toDomain().let { it.copy(source = it.source.ifBlank { "api" }) }
        return alerts
            .ingest(signal)
            .toJson()
            .into(IngestResult.newBuilder())
            .build()
    }

    override suspend fun getAlert(request: IdRequest): Alert = ProtoMappers.alert(queries.get(Ids.of(request.id, "alert id")))

    override suspend fun acknowledgeAlert(request: IdRequest): Alert =
        ProtoMappers.alert(alerts.acknowledge(Ids.of(request.id, "alert id")))

    override suspend fun resolveAlert(request: AlertTextRequest): Alert =
        ProtoMappers.alert(alerts.resolve(Ids.of(request.id, "alert id"), request.text))

    override suspend fun addAlertUpdate(request: AlertTextRequest): Alert =
        ProtoMappers.alert(alerts.addUpdate(Ids.of(request.id, "alert id"), request.text))

    override suspend fun linkAlert(request: LinkAlertRequest): Alert =
        ProtoMappers.alert(alerts.linkIncident(Ids.of(request.id, "alert id"), incidents.idOf(request.incident)))
}

@GrpcService
class ReportGrpc(
    private val reports: Reports,
) : ReportServiceGrpcKt.ReportServiceCoroutineImplBase() {
    override suspend fun getReport(request: ReportRequest): Report {
        val to = request.to.instant(request.hasTo()) ?: Instant.now()
        val from = request.from.instant(request.hasFrom()) ?: to.minus(30, ChronoUnit.DAYS)
        val query = ReportQuery(Ids.of(request.teamList, "team id"), from, to, request.severityList.mapNotNull { it.toDomain<Severity>() })
        return ProtoMappers.report(reports.report(query))
    }
}

@GrpcService
class PolicyGrpc(
    private val policy: DomainPolicy,
    private val directory: Organization,
) : PolicyServiceGrpcKt.PolicyServiceCoroutineImplBase() {
    /** The organization has no scope id. */
    private fun scopeId(
        scope: Scope,
        text: String,
    ) = if (scope == Scope.ORG) null else Ids.of(text, "${scope.name.lowercase()} id")

    @CanRead
    override suspend fun getSettings(request: GetSettingsRequest): SettingsView {
        val scope = request.scope.toDomain<Scope>() ?: Scope.ORG
        val id =
            when (scope) {
                Scope.ORG -> null
                Scope.PROJECT -> directory.project(Ids.of(request.scopeId, "project id")).id
                Scope.TEAM -> directory.team(Ids.of(request.scopeId, "team id")).id
            }
        val can = policy.permissions(scope, id)
        return SettingsViewData(
            policy.schema().map {
                it.toJson()
            },
            policy
                .effectiveAt(
                    scope,
                    id,
                ).map { it.toJson(can[it.key]) },
            policy.raw(scope, id).map { it.toJson() },
        ).into(SettingsView.newBuilder()).build()
    }

    override suspend fun setSetting(request: SetSettingRequest): SettingValue {
        val scope = request.scope.toDomain<Scope>() ?: throw Invalid("scope is required")
        val enforcement = request.enforcement.toDomain<Enforcement>() ?: Enforcement.NONE
        return policy
            .set(scope, scopeId(scope, request.scopeId), request.key, request.value, enforcement)
            .toJson()
            .into(SettingValue.newBuilder())
            .build()
    }

    override suspend fun clearSetting(request: ClearSettingRequest): Empty {
        val scope = request.scope.toDomain<Scope>() ?: throw Invalid("scope is required")
        if (request.key.isBlank()) throw Invalid("key is required")
        policy.clear(scope, scopeId(scope, request.scopeId), request.key)
        return EMPTY
    }

    @CanRead
    override suspend fun listChangeRequests(request: ListChangeRequestsRequest): ChangeRequests =
        policy
            .changeRequests(request.status.toDomain<ChangeRequestStatus>())
            .map {
                it.toJson()
            }.itemsInto(ChangeRequests.newBuilder())
            .build()

    override suspend fun requestChange(request: RequestChangeRequest): ChangeRequest {
        val scope = request.scope.toDomain<Scope>() ?: throw Invalid("scope is required")
        return policy
            .requestChange(scope, scopeId(scope, request.scopeId), request.key, request.value, request.reason)
            .toJson()
            .into(ChangeRequest.newBuilder())
            .build()
    }

    override suspend fun decideChange(request: DecideChangeRequest): ChangeRequest =
        policy
            .decide(Ids.of(request.id, "change request id"), request.approve, request.note)
            .toJson()
            .into(ChangeRequest.newBuilder())
            .build()
}

@GrpcService
class AgentGrpc(
    private val agents: Agents,
    private val llm: LlmSettings,
    private val mcp: McpServers,
) : AgentServiceGrpcKt.AgentServiceCoroutineImplBase() {
    override suspend fun listAgents(request: Empty): AgentConfigs =
        agents
            .list()
            .map { it.toJson() }
            .itemsInto(AgentConfigs.newBuilder())
            .build()

    @CanRead
    override suspend fun listEligibleAgents(request: EligibleAgentsRequest): AgentConfigs {
        val action = request.action.toDomain<AgentAction>() ?: throw Invalid("action is required")
        return agents
            .eligible(action)
            .map { it.toJson() }
            .itemsInto(AgentConfigs.newBuilder())
            .build()
    }

    override suspend fun getAgent(request: IdRequest): AgentConfig =
        agents
            .get(Ids.of(request.id, "agent id"))
            .toJson()
            .into(AgentConfig.newBuilder())
            .build()

    override suspend fun createAgent(request: AgentInput): AgentCredentials =
        agents
            .create(request.decode<AgentInputJson>().toDomain())
            .toJson()
            .into(AgentCredentials.newBuilder())
            .build()

    override suspend fun updateAgent(request: UpdateAgentRequest): AgentConfig =
        agents
            .update(Ids.of(request.id, "agent id"), request.agent.decode<AgentInputJson>().toDomain())
            .toJson()
            .into(AgentConfig.newBuilder())
            .build()

    override suspend fun deleteAgent(request: IdRequest): Empty = EMPTY.also { agents.delete(Ids.of(request.id, "agent id")) }

    override suspend fun rotateAgentCredentials(request: IdRequest): AgentCredentials =
        agents
            .rotateCredentials(Ids.of(request.id, "agent id"))
            .toJson()
            .into(AgentCredentials.newBuilder())
            .build()

    override suspend fun getLlm(request: Empty): LlmView =
        llm
            .llm()
            .toJson()
            .into(LlmView.newBuilder())
            .build()

    override suspend fun updateLlm(request: LlmInput): LlmView {
        val input =
            request.decode<LlmInputJson>().toDomain().copy(
                headers = request.headersMap.takeIf { request.replaceHeaders },
                tokenParams = request.tokenParamsMap.takeIf { request.replaceTokenParams },
            )
        return llm
            .updateLlm(input)
            .toJson()
            .into(LlmView.newBuilder())
            .build()
    }

    override suspend fun listMcpServers(request: Empty): McpServerViews =
        mcp
            .mcpServers()
            .map {
                it.toJson()
            }.itemsInto(McpServerViews.newBuilder())
            .build()

    override suspend fun saveMcpServer(request: SaveMcpServerRequest): McpServerView =
        mcp
            .saveMcpServer(
                Ids.ofOrNull(request.id, "MCP server id"),
                request.decode<McpServerInputJson>().toDomain(),
            ).toJson()
            .into(McpServerView.newBuilder())
            .build()

    override suspend fun deleteMcpServer(request: IdRequest): Empty =
        EMPTY.also { mcp.deleteMcpServer(Ids.of(request.id, "MCP server id")) }
}

@GrpcService
class AgentRunGrpc(
    private val agents: DomainAgentRuns,
    private val runs: RunQueries,
    private val invocation: AgentInvocation,
    private val incidents: IncidentQueries,
) : AgentRunServiceGrpcKt.AgentRunServiceCoroutineImplBase() {
    override suspend fun listRuns(request: ListRunsRequest): AgentRuns {
        val p = caller()
        val runs =
            when (request.subjectKind.toDomain<SubjectKind>()) {
                SubjectKind.INCIDENT -> runs.runsFor(incidents.idOf(request.subjectRef))
                SubjectKind.ALERT -> runs.runsFor(Ids.of(request.subjectRef, "alert id"))
                null -> runs.recentRuns(request.limit.orDefault(50))
            }
        return runs.map { it.toJson() }.itemsInto(AgentRuns.newBuilder()).build()
    }

    override suspend fun getRun(request: IdRequest): AgentRun =
        runs
            .run(Ids.of(request.id, "run id"))
            .toJson()
            .into(AgentRun.newBuilder())
            .build()

    override suspend fun startRun(request: StartRunRequest): AgentRun {
        val action = request.action.toDomain<AgentAction>() ?: throw Invalid("action is required")
        val kind = request.subjectKind.toDomain<SubjectKind>() ?: throw Invalid("subject_kind is required")
        val agentId = Ids.ofOrNull(request.agentId, "agent id")
        val subjectId = if (kind == SubjectKind.INCIDENT) incidents.idOf(request.subjectRef) else Ids.of(request.subjectRef, "alert id")
        return invocation
            .invoke(action, kind, subjectId, agentId, request.prompt)
            .toJson()
            .into(AgentRun.newBuilder())
            .build()
    }

    override suspend fun cancelRun(request: IdRequest): AgentRun =
        agents
            .cancel(Ids.of(request.id, "run id"))
            .toJson()
            .into(AgentRun.newBuilder())
            .build()

    override suspend fun claimRuns(request: ClaimRunsRequest): ClaimedRuns =
        agents
            .claim(request.limit.orDefault(5))
            .map { it.toJson() }
            .itemsInto(ClaimedRuns.newBuilder())
            .build()

    override suspend fun reportProgress(request: RunProgressRequest): AgentRun =
        agents
            .progress(Ids.of(request.id, "run id"), request.text)
            .toJson()
            .into(AgentRun.newBuilder())
            .build()

    override suspend fun completeRun(request: CompleteRunRequest): AgentRun =
        agents
            .complete(Ids.of(request.id, "run id"), request.success, request.output, request.error)
            .toJson()
            .into(AgentRun.newBuilder())
            .build()

    override suspend fun approveRun(request: IdRequest): AgentRun =
        agents
            .approve(Ids.of(request.id, "run id"))
            .toJson()
            .into(AgentRun.newBuilder())
            .build()

    override suspend fun rejectRun(request: RejectRunRequest): AgentRun =
        agents
            .reject(Ids.of(request.id, "run id"), request.reason)
            .toJson()
            .into(AgentRun.newBuilder())
            .build()
}

@Serializable private data class AuditStatusView(
    val schema: String,
    val instance: String,
    val reads: Boolean,
    val accepted: Long,
    val dropped: Long,
    val sinks: List<SinkStatsView>,
)

@Serializable private data class SinkStatsView(
    val name: String,
    val delivered: Long,
    val failures: Long,
    val dropped: Long,
    val pending: Long,
    val lastError: String?,
)

@GrpcService
class AuditGrpc(
    private val auditLog: AuditHealth,
    registry: MeterRegistry,
) : AuditServiceGrpcKt.AuditServiceCoroutineImplBase() {
    init {
        Gauge.builder("mayday.audit.accepted", auditLog) { it.stats().accepted.toDouble() }.register(registry)
        Gauge.builder("mayday.audit.dropped", auditLog) { it.stats().securityDropped.toDouble() }.tag("lane", "security").register(registry)
        Gauge.builder("mayday.audit.dropped", auditLog) { it.stats().readsDropped.toDouble() }.tag("lane", "reads").register(registry)
        auditLog.stats().sinks.forEach { s ->
            fun sink(
                metric: String,
                f: (SinkStats) -> Long,
            ) = Gauge
                .builder(metric, auditLog) { a ->
                    f(
                        a.stats().sinks.first {
                            it.name ==
                                s.name
                        },
                    ).toDouble()
                }.tag("sink", s.name)
                .register(registry)
            sink("mayday.audit.sink.delivered") { it.delivered }
            sink("mayday.audit.sink.failures") { it.failures }
            sink("mayday.audit.sink.dropped") { it.dropped }
            sink("mayday.audit.sink.pending") { it.pending }
        }
    }

    @IsAdmin
    override suspend fun getAuditStatus(request: Empty): AuditStatus {
        val s = auditLog.stats()
        return AuditStatusView(
            AUDIT_SCHEMA,
            auditLog.instance,
            auditLog.reads,
            s.accepted,
            s.dropped,
            s.sinks.map {
                SinkStatsView(it.name, it.delivered, it.failures, it.dropped, it.pending, it.lastError)
            },
        ).into(AuditStatus.newBuilder())
            .build()
    }
}

/**
 * Live domain events. One bus listener converts each event to protobuf once and hands it to the streams that want it, on one
 * fan-out coroutine, so a publisher never waits for thousands of streams. Each stream has a bounded buffer: when a slow client lets
 * it fill, the buffer is emptied and the client gets one `events.resync`, so it reloads instead of missing events silently.
 * Each ping checks the credentials again: an expired token or a disabled user ends the stream within one ping.
 */
@GrpcService
class EventGrpc(
    events: EventBus,
    private val identity: Identity,
    props: GrpcApiProperties,
    registry: MeterRegistry,
) : EventServiceGrpcKt.EventServiceCoroutineImplBase(),
    DisposableBean {
    private val perPrincipal = props.maxStreamsPerPrincipal
    private val pingMillis = props.livePingInterval.toMillis()
    private val byPrincipal = java.util.concurrent.ConcurrentHashMap<String, AtomicInteger>()
    private val sinks: MutableSet<Sink> =
        java.util.concurrent.ConcurrentHashMap
            .newKeySet()
    private val queue = Channel<DomainEvent>(QUEUE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val busSubscription: AutoCloseable

    /** What one stream wants (see SubscribeRequest). The filter saves work; it is not an access rule. */
    private class Sink(
        request: SubscribeRequest,
    ) {
        private val exact = request.typesList.filterNot { it.endsWith("*") }.toSet()
        private val prefixes = request.typesList.filter { it.endsWith("*") }.map { it.dropLast(1) }
        private val subjects = request.subjectIdsList.toSet()
        private val all = exact.isEmpty() && prefixes.isEmpty() && subjects.isEmpty()
        val channel = Channel<Event>(BUFFER)
        val overflow =
            java.util.concurrent.atomic
                .AtomicBoolean()

        fun wants(e: DomainEvent) =
            all || e.type == EventBus.RESYNC || e.type in exact || prefixes.any { e.type.startsWith(it) } ||
                (subjects.isNotEmpty() && (e.subjectId?.toString() in subjects || e.data["subjectId"]?.toString() in subjects))

        fun offer(e: Event) {
            if (!channel.trySend(e).isSuccess) overflow.set(true)
        }
    }

    init {
        Gauge.builder("mayday.live.connections", sinks) { it.size.toDouble() }.register(registry)
        busSubscription =
            events.subscribe { e ->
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

    override fun subscribe(request: SubscribeRequest): Flow<Event> =
        flow {
            val caller = caller()
            if (TokenScope.READ !in caller.scopes) throw Forbidden()
            val mine = byPrincipal.computeIfAbsent(caller.actor.ref) { AtomicInteger() }
            if (mine.incrementAndGet() > perPrincipal) {
                mine.decrementAndGet()
                throw ResourceExhausted("Too many open live streams for one user. Close some tabs.")
            }
            val sink = Sink(request)
            sinks += sink
            try {
                emit(ping())
                val events =
                    sink.channel.receiveAsFlow().map { e ->
                        if (sink.overflow.getAndSet(false)) {
                            while (sink.channel.tryReceive().isSuccess) Unit
                            RESYNC_EVENT
                        } else {
                            e
                        }
                    }
                emitAll(merge(events, heartbeat()))
            } finally {
                sinks -= sink
                if (mine.decrementAndGet() <= 0) byPrincipal.remove(caller.actor.ref, mine)
            }
        }

    private fun heartbeat(): Flow<Event> =
        flow {
            while (true) {
                delay(pingMillis.milliseconds)
                (SecurityContextHolder.getContext().authentication as? CallerToken)?.requireUnexpired(Instant.now())
                identity.requireActive()
                emit(ping())
            }
        }

    private fun ping() = ProtoMappers.event(DomainEvent("ping", null, Instant.now()))

    companion object {
        const val BUFFER = 256
        private const val QUEUE = 8192
        private val RESYNC_EVENT: Event = Event.newBuilder().setType(EventBus.RESYNC).build()
    }
}

@GrpcService
class RunbookGrpc(
    private val runbooks: Runbooks,
    private val queries: RunbookQueries,
) : RunbookServiceGrpcKt.RunbookServiceCoroutineImplBase() {
    override suspend fun listRunbooks(request: ListRunbooksRequest): AgentRunbooks {
        val team = Ids.of(request.teamId, "team id")
        return withPermissions(queries.list(team))
            .itemsInto(AgentRunbooks.newBuilder())
            .setAutonomy(runbooks.autonomy(team).toJson().into(RunbookAutonomy.newBuilder()))
            .build()
    }

    private suspend fun withPermissions(list: List<Runbook>): List<RunbookJson> {
        val can = runbooks.permissions(list)
        return list.map { it.toJson(can[it.id]) }
    }

    private suspend fun runbook(rb: Runbook): AgentRunbook = withPermissions(listOf(rb)).single().into(AgentRunbook.newBuilder()).build()

    override suspend fun getRunbook(request: IdRequest): AgentRunbook = runbook(queries.get(Ids.of(request.id, "runbook id")))

    override suspend fun saveRunbook(request: SaveAgentRunbookRequest): AgentRunbook {
        val input = request.decode<RunbookInputJson>().toDomain()
        val rb =
            if (request.id.isBlank()) {
                runbooks.create(input)
            } else {
                runbooks.update(Ids.of(request.id, "runbook id"), input, if (request.hasVersion()) request.version else null)
            }
        return runbook(rb)
    }

    override suspend fun approveRunbook(request: ApproveRunbookRequest): AgentRunbook =
        runbook(runbooks.approve(Ids.of(request.id, "runbook id"), request.version))

    override suspend fun revokeRunbook(request: IdRequest): AgentRunbook = runbook(runbooks.revoke(Ids.of(request.id, "runbook id")))
}

@GrpcService
class HistoryGrpc(
    private val history: History,
) : HistoryServiceGrpcKt.HistoryServiceCoroutineImplBase() {
    override suspend fun listActivity(request: SubjectRef): ActivityEntries =
        history
            .list(request.subject())
            .map { it.toActivityJson() }
            .itemsInto(ActivityEntries.newBuilder())
            .build()

    override suspend fun reportActivity(request: ReportActivityRequest): ActivityEntryProto {
        val kind =
            ActivityKind.entries.firstOrNull { it.name == ProtoJson.enumName(request.kind.valueDescriptor) }
                ?: throw Invalid("kind is required")
        val e = history.report(request.subject.subject(), kind, request.text, request.dataMap, request.at.instant(request.hasAt()))
        return e.toActivityJson().into(ActivityEntryProto.newBuilder()).build()
    }

    private fun SubjectRef.subject(): Subject {
        val type =
            SubjectType.entries.firstOrNull { it.name == ProtoJson.enumName(type.valueDescriptor) }
                ?: throw Invalid("subject type is required")
        return Subject(type, Ids.of(id, "subject id"))
    }
}
