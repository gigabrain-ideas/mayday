package mayday.shared.application.grpc

import com.google.protobuf.Descriptors.Descriptor
import com.google.protobuf.Descriptors.EnumDescriptor
import com.google.protobuf.Message
import kotlinx.serialization.KSerializer
import kotlinx.serialization.serializer
import mayday.agents.domain.model.Agent
import mayday.agents.domain.model.AgentAction
import mayday.agents.domain.model.AgentKind
import mayday.agents.domain.model.AgentRun
import mayday.agents.domain.model.AgentTrigger
import mayday.agents.domain.model.AlertSubject
import mayday.agents.domain.model.ClaimedRun
import mayday.agents.domain.model.Delivery
import mayday.agents.domain.model.IncidentSubject
import mayday.agents.domain.model.RunStatus
import mayday.agents.domain.model.RunTrigger
import mayday.agents.domain.model.SubjectKind
import mayday.agents.domain.model.TriggerEvent
import mayday.alerting.domain.model.Alert
import mayday.alerting.domain.model.AlertStatus
import mayday.api.v1.AgentRunbook
import mayday.api.v1.CreateOverrideRequest
import mayday.api.v1.DeclareIncidentRequest
import mayday.history.domain.model.ActivityEntry
import mayday.history.domain.model.ActivityKind
import mayday.history.domain.model.Subject
import mayday.incidents.domain.model.ActionItem
import mayday.incidents.domain.model.Incident
import mayday.incidents.domain.model.IncidentStatus
import mayday.incidents.domain.model.Postmortem
import mayday.incidents.domain.model.PostmortemStatus
import mayday.oncall.domain.model.DailyWindow
import mayday.oncall.domain.model.Escalation
import mayday.oncall.domain.model.EscalationLevel
import mayday.oncall.domain.model.EscalationPage
import mayday.oncall.domain.model.EscalationPolicy
import mayday.oncall.domain.model.EscalationStatus
import mayday.oncall.domain.model.EscalationTarget
import mayday.oncall.domain.model.OnCall
import mayday.oncall.domain.model.PeriodUnit
import mayday.oncall.domain.model.Schedule
import mayday.oncall.domain.model.ScheduleOverride
import mayday.oncall.domain.model.ScheduleOverrideView
import mayday.oncall.domain.model.SchedulePeriod
import mayday.oncall.domain.model.SchedulePermissions
import mayday.oncall.domain.model.ScheduleRotation
import mayday.oncall.domain.model.TargetKind
import mayday.organization.domain.model.OrgRole
import mayday.organization.domain.model.Team
import mayday.organization.domain.model.TeamLead
import mayday.organization.domain.model.TeamPermissions
import mayday.organization.domain.model.TeamRole
import mayday.organization.domain.model.TokenScope
import mayday.organization.domain.model.User
import mayday.policy.domain.model.ChangeRequest
import mayday.policy.domain.model.ChangeRequestStatus
import mayday.policy.domain.model.EffectiveSetting
import mayday.policy.domain.model.Enforcement
import mayday.policy.domain.model.Scope
import mayday.policy.domain.model.SettingCatalog
import mayday.policy.domain.model.SettingDef
import mayday.policy.domain.model.SettingPermissions
import mayday.policy.domain.model.SettingType
import mayday.policy.domain.model.SettingValue
import mayday.policy.domain.model.Strictness
import mayday.runbooks.domain.model.AlertMatch
import mayday.shared.domain.model.Actor
import mayday.shared.domain.model.ActorKind
import mayday.shared.domain.model.Ids
import mayday.shared.domain.model.Invalid
import mayday.shared.domain.model.Severity
import mayday.shared.infrastructure.json.ActorJson
import mayday.shared.infrastructure.json.AgentConfigJson
import mayday.shared.infrastructure.json.AgentInputJson
import mayday.shared.infrastructure.json.AgentRunJson
import mayday.shared.infrastructure.json.AgentTriggerJson
import mayday.shared.infrastructure.json.AlertDefinitionJson
import mayday.shared.infrastructure.json.AlertJson
import mayday.shared.infrastructure.json.AlertSignalJson
import mayday.shared.infrastructure.json.ChangeRequestJson
import mayday.shared.infrastructure.json.ClaimedRunJson
import mayday.shared.infrastructure.json.DailyWindowJson
import mayday.shared.infrastructure.json.EffectiveSettingJson
import mayday.shared.infrastructure.json.EscalationJson
import mayday.shared.infrastructure.json.EscalationLevelJson
import mayday.shared.infrastructure.json.EscalationPageJson
import mayday.shared.infrastructure.json.EscalationPolicyJson
import mayday.shared.infrastructure.json.EscalationTargetJson
import mayday.shared.infrastructure.json.IncidentJson
import mayday.shared.infrastructure.json.NewIncidentJson
import mayday.shared.infrastructure.json.OnCallJson
import mayday.shared.infrastructure.json.OverrideInputJson
import mayday.shared.infrastructure.json.PostmortemJson
import mayday.shared.infrastructure.json.RunbookJson
import mayday.shared.infrastructure.json.ScheduleJson
import mayday.shared.infrastructure.json.ScheduleOverrideJson
import mayday.shared.infrastructure.json.SchedulePeriodJson
import mayday.shared.infrastructure.json.ScheduleRotationJson
import mayday.shared.infrastructure.json.SettingDefJson
import mayday.shared.infrastructure.json.SettingValueJson
import mayday.shared.infrastructure.json.TeamJson
import mayday.shared.infrastructure.json.TeamMemberJson
import mayday.shared.infrastructure.json.TimelineEntryJson
import mayday.shared.infrastructure.json.UserJson
import mayday.shared.infrastructure.json.toJson
import java.time.Instant
import java.time.LocalTime
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import mayday.api.v1.Actor as ActorProto
import mayday.api.v1.ActorKind as ActorKindProto
import mayday.api.v1.AgentAction as AgentActionProto
import mayday.api.v1.AgentConfig as AgentConfigProto
import mayday.api.v1.AgentInput as AgentInputProto
import mayday.api.v1.AgentKind as AgentKindProto
import mayday.api.v1.AgentRun as AgentRunProto
import mayday.api.v1.AgentTrigger as AgentTriggerProto
import mayday.api.v1.Alert as AlertProto
import mayday.api.v1.AlertDefinition as AlertDefinitionProto
import mayday.api.v1.AlertSignal as AlertSignalProto
import mayday.api.v1.AlertStatus as AlertStatusProto
import mayday.api.v1.ChangeRequest as ChangeRequestProto
import mayday.api.v1.ChangeRequestStatus as ChangeRequestStatusProto
import mayday.api.v1.ClaimedRun as ClaimedRunProto
import mayday.api.v1.DailyWindow as DailyWindowProto
import mayday.api.v1.Delivery as DeliveryProto
import mayday.api.v1.EffectiveSetting as EffectiveSettingProto
import mayday.api.v1.Enforcement as EnforcementProto
import mayday.api.v1.EntryKind as EntryKindProto
import mayday.api.v1.Escalation as EscalationProto
import mayday.api.v1.EscalationLevel as EscalationLevelProto
import mayday.api.v1.EscalationPage as EscalationPageProto
import mayday.api.v1.EscalationPolicy as EscalationPolicyProto
import mayday.api.v1.EscalationStatus as EscalationStatusProto
import mayday.api.v1.EscalationTarget as EscalationTargetProto
import mayday.api.v1.Incident as IncidentProto
import mayday.api.v1.IncidentStatus as IncidentStatusProto
import mayday.api.v1.OnCall as OnCallProto
import mayday.api.v1.OrgRole as OrgRoleProto
import mayday.api.v1.PeriodUnit as PeriodUnitProto
import mayday.api.v1.Postmortem as PostmortemProto
import mayday.api.v1.PostmortemStatus as PostmortemStatusProto
import mayday.api.v1.RunStatus as RunStatusProto
import mayday.api.v1.RunTrigger as RunTriggerProto
import mayday.api.v1.Schedule as ScheduleProto
import mayday.api.v1.ScheduleOverride as ScheduleOverrideProto
import mayday.api.v1.SchedulePeriod as SchedulePeriodProto
import mayday.api.v1.ScheduleRotation as ScheduleRotationProto
import mayday.api.v1.Scope as ScopeProto
import mayday.api.v1.SettingDef as SettingDefProto
import mayday.api.v1.SettingType as SettingTypeProto
import mayday.api.v1.SettingValue as SettingValueProto
import mayday.api.v1.Severity as SeverityProto
import mayday.api.v1.Strictness as StrictnessProto
import mayday.api.v1.SubjectKind as SubjectKindProto
import mayday.api.v1.TargetKind as TargetKindProto
import mayday.api.v1.Team as TeamProto
import mayday.api.v1.TeamMember as TeamMemberProto
import mayday.api.v1.TeamRole as TeamRoleProto
import mayday.api.v1.TimelineEntry as TimelineEntryProto
import mayday.api.v1.TokenScope as TokenScopeProto
import mayday.api.v1.TriggerEvent as TriggerEventProto
import mayday.api.v1.User as UserProto
import mayday.runbooks.domain.model.Runbook as RunbookDefinition

/** The gRPC adapter maps domain objects to its JSON DTOs and the DTOs to proto. DTO -> proto -> DTO must not lose data, and the proto enums must match the domain enums. */
class ProtoJsonContractTest {
    private val t0 = Instant.parse("2026-01-02T03:04:05.123456789Z")
    private val t1 = Instant.parse("2026-01-02T05:00:00Z")
    private val idA1 = Ids.new()
    private val idAl1 = Ids.new()
    private val idC1 = Ids.new()
    private val idE1 = Ids.new()
    private val idI1 = Ids.new()
    private val idI2 = Ids.new()
    private val idO1 = Ids.new()
    private val idP1 = Ids.new()
    private val idR1 = Ids.new()
    private val idRb1 = Ids.new()
    private val idS1 = Ids.new()
    private val idT1 = Ids.new()
    private val idT2 = Ids.new()
    private val idU1 = Ids.new()
    private val idU2 = Ids.new()

    private val user = Actor.User(idU1, "Ann")
    private val agent = Actor.Agent(idA1, "Bot", onBehalfOf = idU1)

    private inline fun <reified J, B : Message.Builder> roundTrip(
        value: J,
        builder: B,
    ): J = value.into(builder).build().decode<J>()

    private val minimalIncident =
        Incident(
            idI1,
            1,
            "INC-1",
            "Down",
            severity = Severity.SEV3,
            teamIds = listOf(idT1),
            reportedAt = t0,
            createdBy = Actor.system,
            createdAt = t0,
            updatedAt = t0,
        )

    private val fullIncident =
        Incident(
            idI2,
            42,
            "OPS-42",
            "Checkout down",
            "Errors everywhere",
            Severity.SEV1,
            IncidentStatus.MONITORING,
            listOf(idT1, idT2),
            commanderId = idU1,
            impactStartedAt = t0,
            impactEndedAt = t1,
            discoveredAt = t0,
            reportedAt = t0,
            acknowledgedAt = t0,
            resolvedAt = t1,
            postmortemRequired = true,
            postmortemDueAt = t1,
            postmortem =
                Postmortem(
                    PostmortemStatus.IN_REVIEW,
                    "s",
                    "i",
                    "rc",
                    "d",
                    "r",
                    "l",
                    listOf(ActionItem("fix", "ann", true), ActionItem("doc")),
                    agent,
                    t1,
                ),
            resolutionNotes = "Rolled back",
            alertIds = listOf(idAl1),
            labels = mapOf("env" to "prod", "region" to "eu"),
            createdBy = user,
            createdAt = t0,
            updatedAt = t1,
            version = 9,
        )

    @Test
    fun `incident with every optional field unset`() {
        assertEquals(minimalIncident.toJson(), roundTrip(minimalIncident.toJson(), IncidentProto.newBuilder()))
        val proto = minimalIncident.toJson().into(IncidentProto.newBuilder()).build()
        assertFalse(proto.hasCommanderId() || proto.hasPostmortem() || proto.hasResolvedAt())
    }

    @Test
    fun `incident with every optional field set`() {
        assertEquals(fullIncident.toJson(), roundTrip(fullIncident.toJson(), IncidentProto.newBuilder()))
        val proto = fullIncident.toJson().into(IncidentProto.newBuilder()).build()
        assertEquals(SeverityProto.SEVERITY_SEV1, proto.severity)
        assertEquals(t0.nano, proto.impactStartedAt.nanos)
    }

    @Test
    fun `escalation policy and escalation`() {
        val target = { k: TargetKind, id: UUID -> EscalationTarget(k, id) }
        val p =
            EscalationPolicy(
                idP1,
                idT1,
                "Default",
                "d",
                listOf(
                    EscalationLevel(5, listOf(target(TargetKind.SCHEDULE, idS1))),
                    EscalationLevel(10, listOf(target(TargetKind.USER, idU1), target(TargetKind.USER, idU2))),
                ),
                2,
                true,
                t0,
                t1,
                4,
            )
        assertEquals(p.toJson(), roundTrip(p.toJson(), EscalationPolicyProto.newBuilder()))
        val e =
            Escalation(
                idA1,
                idT1,
                idP1,
                EscalationStatus.ACTIVE,
                1,
                2,
                t1,
                listOf(EscalationPage(t0, 1, 0, listOf(idU1)), EscalationPage(t1, 2, 0, emptyList(), true)),
                t0,
                t1,
                3,
            )
        assertEquals(e.toJson(), roundTrip(e.toJson(), EscalationProto.newBuilder()))
        val done = e.copy(status = EscalationStatus.EXHAUSTED, nextAt = null)
        assertEquals(done.toJson(), roundTrip(done.toJson(), EscalationProto.newBuilder()))
    }

    @Test
    fun `on-call schedule, override, shift and on-call entry`() {
        val s =
            Schedule(
                idS1,
                listOf(idT1),
                "Primary",
                "Europe/Berlin",
                listOf(
                    ScheduleRotation(
                        "day",
                        t0,
                        2,
                        PeriodUnit.DAYS,
                        listOf(idU1, idU2),
                        listOf(DailyWindow(LocalTime.of(9, 0), LocalTime.of(17, 30))),
                    ),
                    ScheduleRotation(startsAt = t1),
                ),
                "d",
                t0,
                t1,
                3,
            )
        val can = s.toJson(SchedulePermissions(manage = false, coverSelf = true, coverOthers = true))
        assertEquals(can, roundTrip(can, ScheduleProto.newBuilder()))
        val o = ScheduleOverrideView(ScheduleOverride(idO1, idS1, idU2, t0, t1, "sick", idU1, t0), listOf(idT1))
        val removable = o.toJson(canRemove = true)
        assertEquals(removable, roundTrip(removable, ScheduleOverrideProto.newBuilder()))
        listOf(
            SchedulePeriod(idS1, idU1, t0, t1, idO1),
            SchedulePeriod(idS1, null, t0, t1),
            SchedulePeriod(idS1, idU2, t0, t1, rotation = 1),
        ).forEach {
            assertEquals(it.toJson(), roundTrip(it.toJson(), SchedulePeriodProto.newBuilder()))
        }
        val c = OnCall(idS1, "Primary", listOf(idT1), idU1, t1, idO1)
        assertEquals(c.toJson(), roundTrip(c.toJson(), OnCallProto.newBuilder()))
        val empty = OnCall(idS1, "Primary", listOf(idT1))
        assertEquals(empty.toJson(), roundTrip(empty.toJson(), OnCallProto.newBuilder()))
    }

    @Test
    fun `team keeps its group links and team members carry the managed flag`() {
        val t = Team(idT1, "sre", "SRE", idP1, "d", t0, setOf("g1"), setOf("g1-owners"))
        val led = t.toJson(TeamPermissions(manageMembers = true, manageOnCall = false))
        assertEquals(led, roundTrip(led, TeamProto.newBuilder()))
        val m = TeamLead(idT1, Actor.User(idU1, "Ann"), "ann@example.com", true, false)
        assertEquals(m.toJson(), roundTrip(m.toJson(), TeamMemberProto.newBuilder()))
    }

    @Test
    fun `users never carry their identity provider groups`() {
        val u =
            User(
                idU1,
                "a@example.com",
                "A",
                createdAt = t0,
                idpGroups = setOf("secret-group"),
                scimGroups = setOf("g"),
                scimExternalId = "e",
            )
        val proto = u.toJson().into(UserProto.newBuilder()).build()
        assertFalse(proto.toString().contains("secret-group"))
    }

    @Test
    fun `timeline entry`() {
        val e = ActivityEntry(idE1, Subject.incident(idI1), t0, ActivityKind.RESOLUTION, agent, "Done", mapOf("from" to "SEV2"))
        assertEquals(e.toJson(), roundTrip(e.toJson(), TimelineEntryProto.newBuilder()))
    }

    @Test
    fun alert() {
        val minimal =
            Alert(idAl1, "fp", "api", "Disk", severity = Severity.SEV4, teamIds = listOf(idT1), firstSeenAt = t0, lastSeenAt = t0)
        val full =
            minimal.copy(
                description = "d",
                status = AlertStatus.ACKNOWLEDGED,
                labels = mapOf("a" to "b"),
                externalUrl = "https://x",
                incidentId = idI1,
                count = 12,
                acknowledgedBy = user,
                resolvedAt = t1,
                version = 3,
            )
        assertEquals(minimal.toJson(), roundTrip(minimal.toJson(), AlertProto.newBuilder()))
        assertEquals(full.toJson(), roundTrip(full.toJson(), AlertProto.newBuilder()))
    }

    private val run =
        AgentRun(
            idR1,
            idA1,
            "Bot",
            AgentAction.PATCH,
            SubjectKind.ALERT,
            idAl1,
            "Disk",
            RunStatus.RUNNING,
            RunTrigger.AUTO,
            agent,
            onBehalfOf = idU1,
            prompt = "p",
            output = "o",
            error = "e",
            createdAt = t0,
            startedAt = t0,
            finishedAt = t1,
        )

    @Test
    fun `agent run drops only the internal version`() {
        assertEquals(run.toJson(), roundTrip(run.toJson(), AgentRunProto.newBuilder()))
        assertEquals(run.toJson(), roundTrip(run.copy(version = 5).toJson(), AgentRunProto.newBuilder()))
        val bare = run.copy(onBehalfOf = null, startedAt = null, finishedAt = null, prompt = "", output = "", error = "")
        assertEquals(bare.toJson(), roundTrip(bare.toJson(), AgentRunProto.newBuilder()))
    }

    @Test
    fun `agent config`() {
        val c =
            Agent(
                idA1,
                "Bot",
                "desc",
                AgentKind.EXTERNAL,
                Delivery.PULL,
                "https://hook",
                "set",
                setOf(AgentAction.ANALYZE, AgentAction.RUNBOOK),
                listOf(AgentTrigger(TriggerEvent.ALERT_CREATED, Severity.SEV3, listOf(idT1), AgentAction.RUNBOOK)),
                OrgRole.MEMBER,
                false,
                "be brief",
                "bot-client",
                mapOf(idT1 to TeamRole.ADMIN),
                t0,
                t1,
            )
        assertEquals(c.toJson(), roundTrip(c.toJson(), AgentConfigProto.newBuilder()))
        val bare = c.copy(endpointUrl = null, secretSealed = "", triggers = emptyList())
        assertEquals(bare.toJson(), roundTrip(bare.toJson(), AgentConfigProto.newBuilder()))
    }

    @Test
    fun user() {
        val u =
            User(
                idU1,
                "a@example.com",
                "Ann",
                OrgRole.ADMIN,
                mapOf(idT1 to TeamRole.ADMIN, idT2 to TeamRole.MEMBER),
                setOf(idP1),
                "idp|1",
                true,
                t0,
            )
        assertEquals(u.toJson(), roundTrip(u.toJson(), UserProto.newBuilder()))
        val bare = User(idU2, "b@example.com", "B", createdAt = t0)
        assertEquals(bare.toJson(), roundTrip(bare.toJson(), UserProto.newBuilder()))
    }

    @Test
    fun `setting definitions, effective settings and values`() {
        SettingCatalog.defs.forEach { assertEquals(it.toJson(), roundTrip(it.toJson(), SettingDefProto.newBuilder())) }
        val def = SettingDef("k", "K", "d", SettingType.INT, "3", setOf(Scope.ORG, Scope.TEAM), Strictness.LOWER, 1, 30)
        assertEquals(def.toJson(), roundTrip(def.toJson(), SettingDefProto.newBuilder()))
        val can = SettingPermissions(editable = true, resettable = false, requestable = true)
        val eff = EffectiveSetting("k", "3", Scope.TEAM, Scope.ORG, Enforcement.MINIMUM, "5").toJson(can)
        assertEquals(eff, roundTrip(eff, EffectiveSettingProto.newBuilder()))
        val defaulted = EffectiveSetting("k", "3", null).toJson(can)
        assertEquals(defaulted, roundTrip(defaulted, EffectiveSettingProto.newBuilder()))
        val v = SettingValue(Scope.PROJECT, idP1, "k", "4", Enforcement.LOCKED, true, user, t0)
        assertEquals(v.toJson(), roundTrip(v.toJson(), SettingValueProto.newBuilder()))
        val none = v.copy(enforcement = Enforcement.NONE, exception = false)
        assertEquals(none.toJson(), roundTrip(none.toJson(), SettingValueProto.newBuilder()))
    }

    @Test
    fun `change request`() {
        val open = ChangeRequest(idC1, Scope.TEAM, idT1, "k", "true", "why", requestedBy = user, createdAt = t0)
        assertEquals(open.toJson(), roundTrip(open.toJson(), ChangeRequestProto.newBuilder()))
        val decided = open.copy(status = ChangeRequestStatus.REJECTED, decidedBy = agent, decidedAt = t1, decisionNote = "no")
        assertEquals(decided.toJson(), roundTrip(decided.toJson(), ChangeRequestProto.newBuilder()))
    }

    @Test
    fun `claimed run carries its subject`() {
        val entry = ActivityEntry(idE1, Subject.incident(idI1), t0, ActivityKind.NOTE, user, "Rolled back")
        val c =
            ClaimedRun(
                run,
                "delegated",
                IncidentSubject(
                    fullIncident,
                    listOf(entry),
                    RunbookDefinition(
                        idRb1,
                        listOf(idT1),
                        "Restore",
                        "1. Do it",
                        AlertMatch(),
                        listOf("get_incident"),
                        createdBy = agent,
                        createdAt = t0,
                        updatedAt = t1,
                    ),
                ),
            )
        assertEquals(c.toJson(), roundTrip(c.toJson(), ClaimedRunProto.newBuilder()))
        val alertRun =
            ClaimedRun(
                run,
                null,
                AlertSubject(
                    Alert(
                        idAl1,
                        "fp",
                        "api",
                        "Disk",
                        severity = Severity.SEV4,
                        teamIds = listOf(idT1),
                        firstSeenAt = t0,
                        lastSeenAt = t0,
                    ),
                ),
            )
        assertEquals(alertRun.toJson(), roundTrip(alertRun.toJson(), ClaimedRunProto.newBuilder()))
    }

    @Test
    fun `missing required input and unknown enum values are invalid`() {
        assertFailsWith<Invalid> { DeclareIncidentRequest.getDefaultInstance().decode<NewIncidentJson>() }
        assertFailsWith<Invalid> { SeverityProto.SEVERITY_SEV1.toDomain<IncidentStatus>() }
        assertNull(SeverityProto.SEVERITY_UNSPECIFIED.toDomain<Severity>())
        assertEquals(Severity.SEV2, SeverityProto.SEVERITY_SEV2.toDomain<Severity>())
    }

    private val enums: List<Pair<Array<out Enum<*>>, EnumDescriptor>> =
        listOf(
            Severity.entries.toTypedArray() to SeverityProto.getDescriptor(),
            ActorKind.entries.toTypedArray() to ActorKindProto.getDescriptor(),
            IncidentStatus.entries.toTypedArray() to IncidentStatusProto.getDescriptor(),
            PostmortemStatus.entries.toTypedArray() to PostmortemStatusProto.getDescriptor(),
            ActivityKind.entries.toTypedArray() to EntryKindProto.getDescriptor(),
            AlertStatus.entries.toTypedArray() to AlertStatusProto.getDescriptor(),
            OrgRole.entries.toTypedArray() to OrgRoleProto.getDescriptor(),
            TeamRole.entries.toTypedArray() to TeamRoleProto.getDescriptor(),
            TokenScope.entries.toTypedArray() to TokenScopeProto.getDescriptor(),
            AgentKind.entries.toTypedArray() to AgentKindProto.getDescriptor(),
            Delivery.entries.toTypedArray() to DeliveryProto.getDescriptor(),
            AgentAction.entries.toTypedArray() to AgentActionProto.getDescriptor(),
            TriggerEvent.entries.toTypedArray() to TriggerEventProto.getDescriptor(),
            RunStatus.entries.toTypedArray() to RunStatusProto.getDescriptor(),
            RunTrigger.entries.toTypedArray() to RunTriggerProto.getDescriptor(),
            SubjectKind.entries.toTypedArray() to SubjectKindProto.getDescriptor(),
            Scope.entries.toTypedArray() to ScopeProto.getDescriptor(),
            Enforcement.entries.toTypedArray() to EnforcementProto.getDescriptor(),
            SettingType.entries.toTypedArray() to SettingTypeProto.getDescriptor(),
            Strictness.entries.toTypedArray() to StrictnessProto.getDescriptor(),
            ChangeRequestStatus.entries.toTypedArray() to ChangeRequestStatusProto.getDescriptor(),
            PeriodUnit.entries.toTypedArray() to PeriodUnitProto.getDescriptor(),
            TargetKind.entries.toTypedArray() to TargetKindProto.getDescriptor(),
            EscalationStatus.entries.toTypedArray() to EscalationStatusProto.getDescriptor(),
        )

    @Test
    fun `every domain enum value has a proto value and back`() {
        for ((values, descriptor) in enums) {
            val prefix = ProtoJson.prefix(descriptor)
            assertEquals(prefix + "UNSPECIFIED", descriptor.findValueByNumber(0).name, descriptor.fullName)
            val protoNames =
                descriptor.values
                    .filter { it.number != 0 }
                    .map { it.name.removePrefix(prefix) }
                    .toSet()
            assertEquals(values.map { it.name }.toSet(), protoNames, descriptor.fullName)
        }
    }

    private val messages: List<Pair<KSerializer<*>, Descriptor>> =
        listOf(
            serializer<IncidentJson>() to IncidentProto.getDescriptor(),
            serializer<PostmortemJson>() to PostmortemProto.getDescriptor(),
            serializer<TimelineEntryJson>() to TimelineEntryProto.getDescriptor(),
            serializer<AlertJson>() to AlertProto.getDescriptor(),
            serializer<AlertDefinitionJson>() to AlertDefinitionProto.getDescriptor(),
            serializer<RunbookJson>() to AgentRunbook.getDescriptor(),
            serializer<AgentRunJson>() to AgentRunProto.getDescriptor(),
            serializer<AgentConfigJson>() to AgentConfigProto.getDescriptor(),
            serializer<AgentTriggerJson>() to AgentTriggerProto.getDescriptor(),
            serializer<UserJson>() to UserProto.getDescriptor(),
            serializer<SettingDefJson>() to SettingDefProto.getDescriptor(),
            serializer<EffectiveSettingJson>() to EffectiveSettingProto.getDescriptor(),
            serializer<SettingValueJson>() to SettingValueProto.getDescriptor(),
            serializer<ChangeRequestJson>() to ChangeRequestProto.getDescriptor(),
            serializer<ClaimedRunJson>() to ClaimedRunProto.getDescriptor(),
            serializer<ActorJson>() to ActorProto.getDescriptor(),
            serializer<NewIncidentJson>() to DeclareIncidentRequest.getDescriptor(),
            serializer<AlertSignalJson>() to AlertSignalProto.getDescriptor(),
            serializer<AgentInputJson>() to AgentInputProto.getDescriptor(),
            serializer<ScheduleJson>() to ScheduleProto.getDescriptor(),
            serializer<ScheduleOverrideJson>() to ScheduleOverrideProto.getDescriptor(),
            serializer<SchedulePeriodJson>() to SchedulePeriodProto.getDescriptor(),
            serializer<ScheduleRotationJson>() to ScheduleRotationProto.getDescriptor(),
            serializer<DailyWindowJson>() to DailyWindowProto.getDescriptor(),
            serializer<OnCallJson>() to OnCallProto.getDescriptor(),
            serializer<OverrideInputJson>() to CreateOverrideRequest.getDescriptor(),
            serializer<EscalationPolicyJson>() to EscalationPolicyProto.getDescriptor(),
            serializer<EscalationLevelJson>() to EscalationLevelProto.getDescriptor(),
            serializer<EscalationTargetJson>() to EscalationTargetProto.getDescriptor(),
            serializer<EscalationJson>() to EscalationProto.getDescriptor(),
            serializer<EscalationPageJson>() to EscalationPageProto.getDescriptor(),
            serializer<TeamJson>() to TeamProto.getDescriptor(),
            serializer<TeamMemberJson>() to TeamMemberProto.getDescriptor(),
        )

    @Test
    fun `every proto field has a DTO property with the same JSON name`() {
        for ((ser, descriptor) in messages) {
            val names = (0 until ser.descriptor.elementsCount).map { ser.descriptor.getElementName(it) }.toSet()
            val missing = descriptor.fields.map { it.jsonName }.filter { it !in names }
            assertTrue(missing.isEmpty(), "${descriptor.fullName} has fields without a DTO property: $missing")
        }
    }
}
