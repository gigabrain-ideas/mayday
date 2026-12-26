package mayday.runbooks.domain.primary

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import mayday.ComponentTest
import mayday.Fixture
import mayday.agents.domain.model.AgentAction
import mayday.agents.domain.model.AgentRun
import mayday.agents.domain.model.INTERNAL_AGENT_ID
import mayday.agents.domain.model.LlmBlock
import mayday.agents.domain.model.LlmMessage
import mayday.agents.domain.model.LlmResponse
import mayday.agents.domain.model.LlmRole
import mayday.agents.domain.model.RunStatus
import mayday.agents.domain.model.RunTrigger
import mayday.agents.domain.model.StopReason
import mayday.agents.domain.model.SubjectKind
import mayday.agents.domain.primary.AgentRuns
import mayday.agents.domain.primary.RunQueries
import mayday.agents.domain.secondary.inmemory.ScriptedLlm
import mayday.alerting.domain.model.AlertSignal
import mayday.alerting.domain.model.AlertStatus
import mayday.alerting.domain.primary.AlertQueries
import mayday.alerting.domain.primary.Alerts
import mayday.alerting.domain.secondary.RunbookCoverage
import mayday.eventually
import mayday.history.domain.model.Subject
import mayday.incidents.domain.model.IncidentPatch
import mayday.incidents.domain.model.IncidentStatus
import mayday.incidents.domain.model.NewIncident
import mayday.incidents.domain.primary.Incidents
import mayday.oncall.domain.model.EscalationLevel
import mayday.oncall.domain.model.EscalationPolicyInput
import mayday.oncall.domain.model.EscalationStatus
import mayday.oncall.domain.model.EscalationTarget
import mayday.oncall.domain.model.ScheduleInput
import mayday.oncall.domain.model.ScheduleRotation
import mayday.oncall.domain.model.TargetKind
import mayday.oncall.domain.primary.EscalationQueries
import mayday.oncall.domain.primary.Escalations
import mayday.oncall.domain.primary.OnCallSchedules
import mayday.organization.domain.model.OrgRole
import mayday.organization.domain.model.Principal
import mayday.organization.domain.model.TeamRole
import mayday.organization.domain.model.TokenScope
import mayday.organization.domain.model.User
import mayday.organization.domain.primary.Identity
import mayday.organization.domain.services.asCaller
import mayday.policy.domain.model.Enforcement
import mayday.policy.domain.model.Keys
import mayday.policy.domain.model.Scope
import mayday.runbooks.domain.model.AlertMatch
import mayday.runbooks.domain.model.Runbook
import mayday.runbooks.domain.model.RunbookAutonomy
import mayday.runbooks.domain.model.RunbookInput
import mayday.runbooks.domain.model.RunbookPermissions
import mayday.runbooks.domain.model.RunbookStatus
import mayday.runbooks.domain.primary.RunbookQueries
import mayday.runbooks.domain.primary.Runbooks
import mayday.shared.domain.model.Actor
import mayday.shared.domain.model.ActorKind
import mayday.shared.domain.model.Conflict
import mayday.shared.domain.model.Forbidden
import mayday.shared.domain.model.Ids
import mayday.shared.domain.model.Invalid
import mayday.shared.domain.model.NotFound
import mayday.shared.domain.model.Severity
import mayday.shared.domain.secondary.inmemory.TestClock
import mayday.suspendTest
import org.springframework.beans.factory.annotation.Autowired
import java.time.Duration
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@ComponentTest
class RunbookTest
    @Autowired
    constructor(
        private val clock: TestClock,
        private val f: Fixture,
        private val runbooks: Runbooks,
        private val runbooksQ: RunbookQueries,
        private val agentRuns: AgentRuns,
        private val agentRunsQ: RunQueries,
        private val runbookCoverage: RunbookCoverage,
        private val alerts: Alerts,
        private val alertsQ: AlertQueries,
        private val escalation: Escalations,
        private val escalationQ: EscalationQueries,
        private val identity: Identity,
        private val incidents: Incidents,
        private val onCall: OnCallSchedules,
    ) {
        private val automaticAgent =
            Principal(
                Actor.Agent(INTERNAL_AGENT_ID, "Mayday agent"),
                null,
                OrgRole.MEMBER,
                setOf(TokenScope.READ, TokenScope.WRITE),
                Ids.new(),
            )

        private fun input(
            source: String = "prometheus",
            tools: List<String> = listOf(Runbook.RESOLVE),
            labels: Map<String, String> = emptyMap(),
            team: UUID = f.team.id,
        ) = RunbookInput(
            listOf(team),
            "Disk full",
            "1. Delete old logs.\n2. Verify that disk use is below 80%.",
            AlertMatch(source, labels),
            tools,
        )

        private suspend fun approved(
            input: RunbookInput = input(),
            by: Principal = f.lead,
        ) = asCaller(f.member) {
            runbooks.create(input)
        }.let { asCaller(by) { runbooks.approve(it.id, it.version) } }

        private suspend fun autonomy(on: Boolean = true) =
            asCaller(f.admin) { f.policy.set(Scope.ORG, null, Keys.AGENT_AUTO_REMEDIATION, on.toString(), Enforcement.NONE) }

        private suspend fun policy() {
            val s =
                asCaller(f.lead) {
                    onCall.create(
                        ScheduleInput(
                            listOf(f.team.id),
                            "Primary",
                            "UTC",
                            listOf(
                                ScheduleRotation(
                                    startsAt = clock.instant().minus(Duration.ofDays(1)),
                                    participants = listOf(f.teamAdminUser.id),
                                ),
                            ),
                        ),
                    )
                }
            asCaller(f.lead) {
                escalation.create(
                    EscalationPolicyInput(
                        f.team.id,
                        "Default",
                        levels =
                            listOf(
                                EscalationLevel(5, listOf(EscalationTarget(TargetKind.SCHEDULE, s.id))),
                                EscalationLevel(10, listOf(EscalationTarget(TargetKind.USER, f.memberUser.id))),
                            ),
                        teamDefault = true,
                    ),
                )
            }
        }

        private suspend fun history(alertId: UUID) = f.store.activity.list(Subject.alert(alertId))

        private suspend fun fire(
            source: String = "prometheus",
            severity: Severity = Severity.SEV2,
            labels: Map<String, String> = emptyMap(),
        ) = asCaller(
            f.admin,
        ) { alerts.ingest(AlertSignal("Disk 95% on db-1", severity, listOf("checkout"), source = source, labels = labels)) }.alert

        /** The built-in agent calls [tool] on the alert that the incident in its subject data links. */
        private fun ScriptedLlm.callOnSubjectAlert(
            tool: String,
            before: suspend () -> Unit = {},
        ) = synchronized(script) {
            script.addLast { req ->
                runBlocking { before() }
                val data =
                    req.messages
                        .first()
                        .blocks
                        .filterIsInstance<LlmBlock.Text>()
                        .last()
                        .text
                val id =
                    Regex("\"alertIds\":\\[\"([0-9a-f-]+)\"").find(data)?.groupValues?.get(1)
                        ?: Regex("\"alert\":\\{\"id\":\"([0-9a-f-]+)\"").find(data)!!.groupValues[1]
                LlmResponse(
                    LlmMessage(
                        LlmRole.ASSISTANT,
                        listOf(
                            LlmBlock.ToolUse(
                                Ids.new().toString(),
                                tool,
                                buildJsonObject {
                                    put("id", id)
                                },
                            ),
                        ),
                    ),
                    StopReason.TOOL_USE,
                )
            }
        }

        private suspend fun autoRun(): AgentRun {
            eventually { asCaller(f.viewer) { agentRunsQ.recentRuns(10) }.any { it.agentId == INTERNAL_AGENT_ID && it.status.terminal } }
            return asCaller(f.viewer) { agentRunsQ.recentRuns(10) }.single { it.agentId == INTERNAL_AGENT_ID }
        }

        // ---- approval ----

        @Test
        fun `members draft runbooks and only a team owner approves them, as a person, in the version they read`() =
            suspendTest {
                assertFailsWith<Forbidden> { asCaller(f.viewer) { runbooks.create(input()) } }
                val d = asCaller(f.member) { runbooks.create(input()) }
                assertEquals(RunbookStatus.DRAFT, d.status)
                assertFailsWith<Forbidden> { asCaller(f.member) { runbooks.approve(d.id, d.version) } }
                val otherOwner = identity.principalForUser(f.teamAdminUser.copy(teams = mapOf(f.other.id to TeamRole.ADMIN)))
                assertFailsWith<Forbidden> { asCaller(otherOwner) { runbooks.approve(d.id, d.version) } }
                val delegated =
                    Principal(
                        Actor.Agent(INTERNAL_AGENT_ID, "Mayday agent", onBehalfOf = f.adminUser.id),
                        f.adminUser,
                        OrgRole.ADMIN,
                        Principal.ALL,
                        Ids.new(),
                    )
                assertFailsWith<Forbidden> { asCaller(delegated) { runbooks.approve(d.id, d.version) } }
                val agentAdmin = Principal(Actor.Agent(Ids.new(), "Ops agent"), null, OrgRole.ADMIN, Principal.ALL)
                assertFailsWith<Forbidden> { asCaller(agentAdmin) { runbooks.approve(d.id, d.version) } }
                assertFailsWith<Conflict> { asCaller(f.lead) { runbooks.approve(d.id, d.version + 1) } }
                val ok = asCaller(f.lead) { runbooks.approve(d.id, d.version) }
                assertEquals(RunbookStatus.APPROVED, ok.status)
                assertEquals(f.teamAdminUser.id, ok.approvedBy?.id)
                assertNotNull(ok.approvedAt)
                assertFailsWith<Conflict> { asCaller(f.admin) { runbooks.approve(ok.id, ok.version) } }
            }

        @Test
        fun `a change of an approved runbook needs a team owner and a new approval`() =
            suspendTest {
                val rb = approved()
                assertFailsWith<Forbidden> {
                    asCaller(f.member) { runbooks.update(rb.id, input(tools = listOf(Runbook.RESOLVE, "restart_pod")), rb.version) }
                }
                assertFailsWith<Conflict> { asCaller(f.lead) { runbooks.update(rb.id, input(), rb.version - 1) } }
                val changed = asCaller(f.lead) { runbooks.update(rb.id, input(tools = listOf(Runbook.RESOLVE, "restart_pod")), rb.version) }
                assertEquals(RunbookStatus.DRAFT, changed.status)
                assertNull(changed.approvedBy)
                assertNull(runbooks.matchFor(fire()))
            }

        @Test
        fun `a change that another team proposes needs an admin of that team and a member of the team that last amended the runbook`() =
            suspendTest {
                val shared = approved(input().copy(teamIds = listOf(f.team.id, f.other.id)))
                assertEquals(f.team.id, shared.amendedByTeam)
                val sreLeadUser =
                    User(
                        Ids.new(),
                        "sre-lead@example.com",
                        "sre-lead",
                        OrgRole.MEMBER,
                        mapOf(f.other.id to TeamRole.ADMIN),
                        emptySet(),
                        createdAt = clock.instant(),
                    )
                f.users.save(sreLeadUser)
                val sreLead = identity.principalForUser(sreLeadUser)
                assertFailsWith<Forbidden> {
                    asCaller(
                        f.member,
                    ) { runbooks.update(shared.id, input().copy(proposingTeam = f.other.id), shared.version) }
                }
                val proposal =
                    asCaller(sreLead) {
                        runbooks.update(
                            shared.id,
                            input(tools = listOf(Runbook.RESOLVE, "restart_pod")).copy(proposingTeam = f.other.id),
                            shared.version,
                        )
                    }
                assertEquals(f.other.id, proposal.proposedByTeam)
                assertEquals(RunbookStatus.DRAFT, proposal.status)
                val half = asCaller(sreLead) { runbooks.approve(proposal.id, proposal.version) }
                assertEquals(RunbookStatus.DRAFT, half.status, "the team that last amended it has not approved yet")
                assertEquals(sreLeadUser.id, half.proposerApproval?.userId)
                assertNull(runbooks.matchFor(fire()))
                assertFailsWith<Forbidden> { asCaller(sreLead) { runbooks.approve(half.id, half.version) } }
                val ok = asCaller(f.member) { runbooks.approve(half.id, half.version) }
                assertEquals(RunbookStatus.APPROVED, ok.status)
                assertEquals(f.memberUser.id, ok.amenderApproval?.userId)
                assertEquals(f.other.id, ok.amendedByTeam, "the proposing team amended it last")
                assertEquals(ok.id, runbooks.matchFor(fire())?.id)
            }

        private suspend fun may(
            by: Principal,
            rb: Runbook,
        ) = asCaller(by) { runbooks.permissions(listOf(rb)) }.getValue(rb.id)

        @Test
        fun `a member edits a draft, and only a team lead approves, changes or revokes the approved runbook`() =
            suspendTest {
                val nothing = RunbookPermissions(edit = false, approve = false, revoke = false)
                val draft = asCaller(f.member) { runbooks.create(input()) }
                assertEquals(RunbookPermissions(edit = true, approve = false, revoke = false), may(f.member, draft))
                assertEquals(RunbookPermissions(edit = true, approve = true, revoke = false), may(f.lead, draft))
                assertEquals(nothing, may(f.viewer, draft))
                val readOnly = identity.principalForUser(f.teamAdminUser, setOf(TokenScope.READ))
                assertEquals(nothing, may(readOnly, draft))
                val agentLead = Principal(Actor.Agent(Ids.new(), "Ops agent"), null, OrgRole.ADMIN, Principal.ALL)
                assertEquals(RunbookPermissions(edit = true, approve = false, revoke = false), may(agentLead, draft))
                val approved = asCaller(f.lead) { runbooks.approve(draft.id, draft.version) }
                assertEquals(nothing, may(f.member, approved))
                assertEquals(RunbookPermissions(edit = true, approve = false, revoke = true), may(f.lead, approved))
            }

        @Test
        fun `a lead of either team approves a runbook that names no proposing team`() =
            suspendTest {
                val old =
                    asCaller(f.member) { runbooks.create(input().copy(teamIds = listOf(f.other.id, f.team.id))) }
                        .copy(proposedByTeam = null, version = 2)
                f.store.runbooks.save(old, 1)
                assertTrue(may(f.lead, old).approve)
                assertFalse(may(f.member, old).approve)
                assertEquals(RunbookStatus.APPROVED, asCaller(f.lead) { runbooks.approve(old.id, old.version) }.status)
            }

        @Test
        fun `a member of the team that amended a runbook last may approve the change of another team once`() =
            suspendTest {
                val shared = approved(input().copy(teamIds = listOf(f.team.id, f.other.id)))
                val change = asCaller(f.admin) { runbooks.update(shared.id, input().copy(proposingTeam = f.other.id), shared.version) }
                assertTrue(may(f.member, change).approve)
                val half = asCaller(f.member) { runbooks.approve(change.id, change.version) }
                assertFalse(may(f.member, half).approve)
                assertTrue(may(f.admin, half).approve)
            }

        @Test
        fun `a member of Checkout who leads SRE changes their approved runbook for SRE and an SRE lead and a Checkout member approve it`() =
            suspendTest {
                val shared = approved(input().copy(teamIds = listOf(f.team.id, f.other.id)))
                val sreLead = f.signedIn(f.memberUser.copy(teams = mapOf(f.team.id to TeamRole.MEMBER, f.other.id to TeamRole.ADMIN)))
                assertTrue(may(sreLead, shared).edit)
                assertFalse(may(f.member, shared).edit, "a person who leads no team of the runbook")
                val saved = asCaller(sreLead) { runbooks.update(shared.id, input(), shared.version) }
                assertEquals(RunbookStatus.DRAFT, saved.status)
                assertEquals(f.other.id, saved.proposedByTeam)
                assertFalse(
                    may(f.lead, asCaller(f.member) { runbooks.approve(saved.id, saved.version) }).approve,
                    "a Checkout lead for SRE",
                )
                val approved = asCaller(sreLead) { runbooks.approve(saved.id, saved.version + 1) }
                assertEquals(RunbookStatus.APPROVED, approved.status)
                assertEquals(f.other.id, approved.amendedByTeam)
            }

        @Test
        fun `a member of Checkout who leads SRE changes a draft of both teams and the change stays a Checkout proposal`() =
            suspendTest {
                val draft = asCaller(f.member) { runbooks.create(input().copy(teamIds = listOf(f.team.id, f.other.id))) }
                val sreLead = f.signedIn(f.memberUser.copy(teams = mapOf(f.team.id to TeamRole.MEMBER, f.other.id to TeamRole.ADMIN)))
                val saved = asCaller(sreLead) { runbooks.update(draft.id, input(), draft.version) }
                assertEquals(f.team.id, saved.proposedByTeam)
                assertFalse(may(sreLead, saved).approve)
                assertTrue(may(f.lead, saved).approve)
            }

        @Test
        fun `a team sees whether agents follow its runbooks alone and which level keeps them from it`() =
            suspendTest {
                suspend fun organization(enforcement: Enforcement) =
                    asCaller(f.admin) { f.policy.set(Scope.ORG, null, Keys.AGENT_AUTO_REMEDIATION, "false", enforcement) }

                suspend fun autonomyOfTeam() = asCaller(f.viewer) { runbooks.autonomy(f.team.id) }
                assertEquals(RunbookAutonomy(on = false), autonomyOfTeam())
                organization(Enforcement.LOCKED)
                assertEquals(RunbookAutonomy(on = false, lockedBy = Scope.ORG), autonomyOfTeam())
                organization(Enforcement.MINIMUM)
                assertEquals(RunbookAutonomy(on = false, lockedBy = Scope.ORG), autonomyOfTeam())
                organization(Enforcement.NONE)
                asCaller(f.lead) { f.policy.set(Scope.TEAM, f.team.id, Keys.AGENT_AUTO_REMEDIATION, "true", Enforcement.NONE) }
                assertEquals(RunbookAutonomy(on = true), autonomyOfTeam())
            }

        @Test
        fun `a runbook names the type of alert and real tool names`() =
            suspendTest {
                assertFailsWith<Invalid> { asCaller(f.member) { runbooks.create(input(source = "")) } }
                assertFailsWith<Invalid> { asCaller(f.member) { runbooks.create(input(tools = listOf("rm -rf /"))) } }
                assertFailsWith<Invalid> { asCaller(f.member) { runbooks.create(input().copy(title = " ")) } }
                assertFailsWith<Invalid> { asCaller(f.member) { runbooks.create(input().copy(body = "")) } }
                assertFailsWith<NotFound> { asCaller(f.member) { runbooks.create(input(team = Ids.new())) } }
            }

        @Test
        fun `only an approved runbook of the alert team covers the alert and the most specific one wins`() =
            suspendTest {
                asCaller(f.member) { runbooks.create(input(source = "prometheus")) }
                assertNull(runbooks.matchFor(fire()), "a draft covers nothing")
                approved(input(team = f.other.id), f.admin)
                assertNull(runbooks.matchFor(fire()), "a runbook of another team covers nothing")
                val broad = approved(input(source = "prometheus"))
                val narrow = approved(input(source = "prometheus", labels = mapOf("service" to "db")))
                assertEquals(broad.id, runbooks.matchFor(fire(labels = mapOf("service" to "web")))?.id)
                assertEquals(narrow.id, runbooks.matchFor(fire(labels = mapOf("service" to "db")))?.id)
                assertNull(runbooks.matchFor(fire(source = "grafana")))
                asCaller(f.lead) { runbooks.revoke(broad.id) }
                assertNull(runbooks.matchFor(fire(labels = mapOf("service" to "web"))), "a revoked runbook covers nothing")
                val fp = approved(RunbookInput(listOf(f.team.id), "By fingerprint", "1. Check.", AlertMatch(fingerprint = "disk-*")))
                val a =
                    asCaller(
                        f.admin,
                    ) { alerts.ingest(AlertSignal("Disk", Severity.SEV3, listOf("checkout"), fingerprint = "disk-db-1")) }.alert
                assertEquals(fp.id, runbooks.matchFor(a)?.id)
            }

        @Test
        fun `a runbook of two teams covers the alerts of each team`() =
            suspendTest {
                val shared = approved(input(source = "prometheus").copy(teamIds = listOf(f.team.id, f.other.id)), f.admin)
                assertEquals(listOf(f.team.id, f.other.id), shared.teamIds)
                val sre =
                    asCaller(
                        f.admin,
                    ) { alerts.ingest(AlertSignal("Disk", Severity.SEV4, listOf("sre"), source = "prometheus")) }.alert
                assertEquals(shared.id, runbooks.matchFor(sre)?.id)
                assertEquals(shared.id, runbooks.matchFor(fire())?.id)
            }

        // ---- resolve with no person ----

        @Test
        fun `the built-in agent follows an approved runbook, resolves the alert and paging stops`() =
            suspendTest {
                policy()
                autonomy()
                val rb = approved()
                f.enableLlm()
                f.llm.callOnSubjectAlert("resolve_alert")
                f.llm.answer("Old logs deleted. Disk at 40%.")
                val alert = fire()
                val run = autoRun()
                assertEquals(RunStatus.SUCCEEDED, run.status)
                assertEquals(rb.id, run.runbookId)
                assertEquals(alert.id, run.alertId)
                val task =
                    (
                        f.llm.requests
                            .first()
                            .messages
                            .first()
                            .blocks
                            .first() as LlmBlock.Text
                    ).text
                assertTrue("Delete old logs." in task, "the approved procedure is part of the task")
                val tools =
                    f.llm.requests
                        .first()
                        .tools
                        .map { it.name }
                assertTrue("resolve_alert" in tools && "raise_to_human" in tools)
                assertFalse("update_incident" in tools, "tools outside the runbook are not offered")
                val done = asCaller(f.viewer) { alertsQ.get(alert.id) }
                assertEquals(AlertStatus.RESOLVED, done.status)
                assertEquals(rb.id, done.resolvedUnderRunbook)
                assertFalse(done.waitsForHuman)
                assertEquals(EscalationStatus.RESOLVED, asCaller(f.viewer) { escalationQ.escalation(alert.id) }.status)
                val pages = f.pager.pages.size
                clock.advance(Duration.ofMinutes(30))
                escalation.tick()
                assertEquals(pages, f.pager.pages.size, "nobody is paged again")
            }

        @Test
        fun `an approved runbook needs the permission for autonomous work`() =
            suspendTest {
                policy()
                val rb = approved()
                f.enableLlm()
                f.llm.callOnSubjectAlert("resolve_alert")
                f.llm.answer("Old logs deleted.")
                val alert = fire()
                val run = autoRun()
                assertNull(run.runbookId, "with agents.auto_remediation off the run follows no runbook")
                val done = asCaller(f.viewer) { alertsQ.get(alert.id) }
                assertNull(done.resolvedUnderRunbook)
                assertTrue(done.waitsForHuman, "a person must confirm")
                assertEquals(EscalationStatus.ACTIVE, asCaller(f.viewer) { escalationQ.escalation(alert.id) }.status)
                assertEquals(RunbookStatus.APPROVED, asCaller(f.viewer) { runbooksQ.get(rb.id) }.status)
            }

        @Test
        fun `an automated agent resolves with no runbook and paging goes on until a person acknowledges`() =
            suspendTest {
                policy()
                autonomy()
                val alert = fire()
                val resolved = asCaller(automaticAgent) { alerts.resolve(alert.id, "Looks fine") }
                assertEquals(AlertStatus.RESOLVED, resolved.status)
                assertEquals(INTERNAL_AGENT_ID, resolved.resolvedBy?.id)
                assertNull(resolved.resolvedUnderRunbook)
                assertTrue(resolved.waitsForHuman)
                assertEquals(EscalationStatus.ACTIVE, asCaller(f.viewer) { escalationQ.escalation(alert.id) }.status)
                assertEquals(
                    resolved,
                    asCaller(automaticAgent) { alerts.acknowledge(alert.id) },
                    "an automated agent cannot confirm its own resolve",
                )
                clock.advance(Duration.ofMinutes(5))
                escalation.tick()
                assertEquals(
                    listOf(f.memberUser.id),
                    f.pager.pages
                        .last()
                        .recipients
                        .map { it.id },
                    "the next level is paged",
                )
                val confirmed = asCaller(f.member) { alerts.acknowledge(alert.id) }
                assertEquals(AlertStatus.RESOLVED, confirmed.status)
                assertFalse(confirmed.waitsForHuman)
                assertEquals(EscalationStatus.RESOLVED, asCaller(f.viewer) { escalationQ.escalation(alert.id) }.status)
            }

        @Test
        fun `a person resolves after an automated agent and paging stops`() =
            suspendTest {
                policy()
                autonomy()
                val alert = fire()
                asCaller(automaticAgent) { alerts.resolve(alert.id) }
                val byPerson = asCaller(f.member) { alerts.resolve(alert.id, "Checked the dashboards") }
                assertEquals(f.memberUser.id, byPerson.resolvedBy?.id)
                assertEquals(EscalationStatus.RESOLVED, asCaller(f.viewer) { escalationQ.escalation(alert.id) }.status)
            }

        @Test
        fun `the monitoring source confirms a resolve by an automated agent and paging stops`() =
            suspendTest {
                policy()
                autonomy()
                val alert = fire()
                asCaller(automaticAgent) { alerts.resolve(alert.id) }
                val r =
                    asCaller(f.admin) {
                        alerts.ingest(
                            AlertSignal(
                                "Disk 95% on db-1",
                                Severity.SEV2,
                                listOf("checkout"),
                                source = "prometheus",
                                status = AlertStatus.RESOLVED,
                            ),
                        )
                    }
                assertEquals(alert.id, r.alert.id)
                assertEquals(ActorKind.SYSTEM, r.alert.resolvedBy?.kind)
                assertFalse(r.alert.waitsForHuman)
                assertEquals(EscalationStatus.RESOLVED, asCaller(f.viewer) { escalationQ.escalation(alert.id) }.status)
            }

        @Test
        fun `a resolve after a person acknowledged needs no confirmation`() =
            suspendTest {
                policy()
                autonomy()
                val alert = fire()
                asCaller(f.member) { alerts.acknowledge(alert.id) }
                val r = asCaller(automaticAgent) { alerts.resolve(alert.id) }
                assertFalse(r.waitsForHuman)
                assertEquals(EscalationStatus.ACKNOWLEDGED, asCaller(f.viewer) { escalationQ.escalation(alert.id) }.status)
            }

        @Test
        fun `an automated agent closes a declared incident and its alerts keep paging`() =
            suspendTest {
                policy()
                autonomy()
                val inc =
                    asCaller(
                        f.member,
                    ) { incidents.declare(NewIncident("Checkout down", severity = Severity.SEV2, teamIds = listOf(f.team.id))) }
                asCaller(automaticAgent) { incidents.update(inc.id, IncidentPatch(status = IncidentStatus.RESOLVED)) }
                val alert = asCaller(f.viewer) { alertsQ.get(inc.alertIds.single()) }
                assertEquals(AlertStatus.RESOLVED, alert.status)
                assertTrue(alert.waitsForHuman)
                assertEquals(EscalationStatus.ACTIVE, asCaller(f.viewer) { escalationQ.escalation(alert.id) }.status)
            }

        @Test
        fun `only an active run of the same agent on the same alert, under a runbook that is still approved, covers a resolve`() =
            suspendTest {
                val rb = approved()
                autonomy()
                val alert = fire(severity = Severity.SEV3)
                val agent = automaticAgent.actor as Actor.Agent

                suspend fun run(
                    status: RunStatus,
                    agentId: UUID = INTERNAL_AGENT_ID,
                    alertId: UUID = alert.id,
                ) = AgentRun(
                    Ids.new(),
                    agentId,
                    "Agent",
                    AgentAction.ANALYZE,
                    SubjectKind.ALERT,
                    alertId,
                    "x",
                    status,
                    RunTrigger.AUTO,
                    Actor.system,
                    createdAt = clock.instant(),
                    alertId = alertId,
                    runbookId = rb.id,
                ).also { f.store.runs.save(it, null) }
                run(RunStatus.SUCCEEDED)
                run(RunStatus.RUNNING, agentId = Ids.new())
                assertNull(runbookCoverage.runbookFor(alert, agent), "a finished run or another agent covers nothing")
                run(RunStatus.RUNNING)
                assertEquals(rb.id, runbookCoverage.runbookFor(alert, agent))
                assertNull(
                    runbookCoverage.runbookFor(alert, agent.copy(onBehalfOf = f.memberUser.id)),
                    "an agent for a person needs no runbook",
                )
                autonomy(false)
                assertNull(runbookCoverage.runbookFor(alert, agent), "with no permission for autonomous work a runbook covers nothing")
                autonomy()
                asCaller(f.lead) { runbooks.revoke(rb.id) }
                assertNull(runbookCoverage.runbookFor(alert, agent), "a revoked runbook covers nothing")
            }

        @Test
        fun `a runbook without resolve_alert never lets the agent resolve alone`() =
            suspendTest {
                policy()
                autonomy()
                approved(input(tools = listOf("add_alert_update")))
                val alert = fire(severity = Severity.SEV3)
                val r =
                    AgentRun(
                        Ids.new(),
                        INTERNAL_AGENT_ID,
                        "Mayday agent",
                        AgentAction.ANALYZE,
                        SubjectKind.ALERT,
                        alert.id,
                        "x",
                        RunStatus.RUNNING,
                        RunTrigger.AUTO,
                        Actor.system,
                        createdAt = clock.instant(),
                        alertId = alert.id,
                        runbookId = runbooks.matchFor(alert)!!.id,
                    )
                f.store.runs.save(r, null)
                assertTrue(asCaller(automaticAgent) { alerts.resolve(alert.id) }.waitsForHuman)
            }

        // ---- raise to a person ----

        @Test
        fun `an agent that leaves the runbook is refused and the alert pages a person`() =
            suspendTest {
                policy()
                autonomy()
                asCaller(f.admin) { f.policy.set(Scope.ORG, null, Keys.ESCALATION_MIN_SEVERITY, "SEV1", Enforcement.NONE) }
                approved()
                f.enableLlm()
                f.llm.callOnSubjectAlert("acknowledge_alert")
                f.llm.answer("stopped")
                f.llm.gate = CompletableDeferred()
                val alert = fire()
                assertTrue(f.pager.pages.isEmpty(), "a SEV2 does not page with page_min_severity SEV1")
                f.llm.gate!!.complete(Unit)
                val run = autoRun()
                assertNotNull(run.raisedAt)
                val after = asCaller(f.viewer) { alertsQ.get(alert.id) }
                assertEquals(AlertStatus.FIRING, after.status, "the refused tool changed nothing")
                assertTrue(history(alert.id).any { it.text.startsWith("Raised to a person") && "acknowledge_alert" in it.text })
                assertEquals(EscalationStatus.ACTIVE, asCaller(f.viewer) { escalationQ.escalation(alert.id) }.status)
                assertEquals(
                    listOf(f.teamAdminUser.id),
                    f.pager.pages
                        .single()
                        .recipients
                        .map { it.id },
                )
                eventually { f.auditSink.records.any { it.action == "run.raised_to_human" } }
            }

        @Test
        fun `a team lead revokes the runbook while the agent works and the agent cannot resolve the alert`() =
            suspendTest {
                policy()
                autonomy()
                val rb = approved()
                f.enableLlm()
                f.llm.callOnSubjectAlert("resolve_alert") { asCaller(f.lead) { runbooks.revoke(rb.id) } }
                f.llm.answer("stopped")
                val alert = fire()
                val run = autoRun()
                assertNotNull(run.raisedAt)
                assertEquals(AlertStatus.FIRING, asCaller(f.viewer) { alertsQ.get(alert.id) }.status)
                assertTrue(history(alert.id).any { it.text.startsWith("Raised to a person") && "revoked" in it.text })
                assertEquals(EscalationStatus.ACTIVE, asCaller(f.viewer) { escalationQ.escalation(alert.id) }.status)
            }

        @Test
        fun `an agent raises a case that the runbook does not cover`() =
            suspendTest {
                policy()
                autonomy()
                approved()
                f.enableLlm()
                synchronized(f.llm.script) {
                    f.llm.script.addLast {
                        LlmResponse(
                            LlmMessage(
                                LlmRole.ASSISTANT,
                                listOf(
                                    LlmBlock.ToolUse(
                                        Ids.new().toString(),
                                        "raise_to_human",
                                        buildJsonObject {
                                            put("reason", "The disk is full of database files, not logs.")
                                        },
                                    ),
                                ),
                            ),
                            StopReason.TOOL_USE,
                        )
                    }
                }
                f.llm.answer("Raised.")
                val alert = fire()
                val run = autoRun()
                assertNotNull(run.raisedAt)
                assertTrue(history(alert.id).any { "database files" in it.text })
            }

        @Test
        fun `a failed runbook run raises the alert to a person once`() =
            suspendTest {
                policy()
                autonomy()
                approved()
                f.enableLlm()
                f.llm.fail(IllegalStateException("model unavailable"))
                val alert = fire()
                val run = autoRun()
                assertEquals(RunStatus.FAILED, run.status)
                val raised: suspend () -> Int = { history(alert.id).count { it.text.startsWith("Raised to a person") } }
                eventually {
                    f.store.runs
                        .get(run.id)!!
                        .raisedAt != null && raised() > 0
                }
                assertEquals(1, raised())
            }

        @Test
        fun `a raise after a resolve under the runbook makes a person confirm the resolve`() =
            suspendTest {
                policy()
                autonomy()
                val rb = approved()
                val alert = fire(severity = Severity.SEV3)
                val r =
                    AgentRun(
                        Ids.new(),
                        INTERNAL_AGENT_ID,
                        "Mayday agent",
                        AgentAction.ANALYZE,
                        SubjectKind.ALERT,
                        alert.id,
                        "x",
                        RunStatus.RUNNING,
                        RunTrigger.AUTO,
                        Actor.system,
                        createdAt = clock.instant(),
                        alertId = alert.id,
                        runbookId = rb.id,
                    )
                f.store.runs.save(r, null)
                val resolved = asCaller(automaticAgent) { alerts.resolve(alert.id) }
                assertEquals(rb.id, resolved.resolvedUnderRunbook)
                assertEquals(EscalationStatus.RESOLVED, asCaller(f.viewer) { escalationQ.escalation(alert.id) }.status)
                val raised = alerts.raiseToHuman(alert.id, automaticAgent.actor, "Verification failed after the resolve")!!
                assertTrue(raised.waitsForHuman)
                assertEquals(EscalationStatus.ACTIVE, asCaller(f.viewer) { escalationQ.escalation(alert.id) }.status)
            }
    }
