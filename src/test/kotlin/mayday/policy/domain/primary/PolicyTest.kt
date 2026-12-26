package mayday.policy.domain.primary

import mayday.ComponentTest
import mayday.Fixture
import mayday.agents.domain.primary.ToolCalls
import mayday.alerting.domain.primary.Alerts
import mayday.incidents.domain.primary.Incidents
import mayday.organization.domain.model.OrgRole
import mayday.organization.domain.model.Principal
import mayday.organization.domain.model.TokenScope
import mayday.organization.domain.model.User
import mayday.organization.domain.primary.Identity
import mayday.organization.domain.services.asCaller
import mayday.policy.domain.model.Enforcement
import mayday.policy.domain.model.Keys
import mayday.policy.domain.model.Scope
import mayday.policy.domain.model.SettingLocked
import mayday.policy.domain.model.SettingPermissions
import mayday.shared.application.mcp.MaydayTools
import mayday.shared.domain.model.Forbidden
import mayday.shared.domain.model.Ids
import mayday.shared.domain.model.Invalid
import mayday.shared.domain.model.NotFound
import mayday.suspendTest
import org.springframework.beans.factory.annotation.Autowired
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

@ComponentTest
class PolicyTest
    @Autowired
    constructor(
        private val f: Fixture,
        private val alerts: Alerts,
        private val identity: Identity,
        private val incidents: Incidents,
        private val maydayTools: MaydayTools,
        private val tools: ToolCalls,
    ) {
        private val policy get() = f.policy

        @Test
        fun `defaults apply when nothing is set`() =
            suspendTest {
                assertEquals("SEV2", policy.effective(listOf(f.team.id))[Keys.POSTMORTEM_MIN_SEVERITY])
            }

        @Test
        fun `team admins override within the admin minimum and cannot go below it`() =
            suspendTest {
                asCaller(f.admin) { policy.set(Scope.ORG, null, Keys.POSTMORTEM_MIN_SEVERITY, "SEV2", Enforcement.MINIMUM) }
                asCaller(f.lead) { policy.set(Scope.TEAM, f.team.id, Keys.POSTMORTEM_MIN_SEVERITY, "SEV4", Enforcement.NONE) }
                assertEquals("SEV4", policy.effective(listOf(f.team.id))[Keys.POSTMORTEM_MIN_SEVERITY])
                assertFailsWith<SettingLocked> {
                    asCaller(f.lead) { policy.set(Scope.TEAM, f.team.id, Keys.POSTMORTEM_MIN_SEVERITY, "SEV1", Enforcement.NONE) }
                }
                assertFailsWith<SettingLocked> {
                    asCaller(f.lead) { policy.set(Scope.TEAM, f.team.id, Keys.POSTMORTEM_MIN_SEVERITY, "NONE", Enforcement.NONE) }
                }
            }

        @Test
        fun `locked settings cannot change and a change request grants an exception`() =
            suspendTest {
                asCaller(f.admin) { policy.set(Scope.ORG, null, Keys.AGENT_AUTO_ANALYSIS, "false", Enforcement.LOCKED) }
                assertFailsWith<SettingLocked> {
                    asCaller(f.lead) { policy.set(Scope.TEAM, f.team.id, Keys.AGENT_AUTO_ANALYSIS, "true", Enforcement.NONE) }
                }
                val cr =
                    asCaller(f.lead) { policy.requestChange(Scope.TEAM, f.team.id, Keys.AGENT_AUTO_ANALYSIS, "true", "Our agent is safe") }
                assertFailsWith<Forbidden> { asCaller(f.lead) { policy.decide(cr.id, true, "") } }
                asCaller(f.admin) { policy.decide(cr.id, true, "OK") }
                assertEquals("true", policy.effective(listOf(f.team.id))[Keys.AGENT_AUTO_ANALYSIS])
                assertEquals("false", policy.effective(listOf(f.other.id))[Keys.AGENT_AUTO_ANALYSIS])
            }

        @Test
        fun `only admins enforce and members cannot change team settings`() =
            suspendTest {
                assertFailsWith<Forbidden> {
                    asCaller(
                        f.lead,
                    ) { policy.set(Scope.TEAM, f.team.id, Keys.POSTMORTEM_DUE_DAYS, "5", Enforcement.LOCKED) }
                }
                assertFailsWith<Forbidden> {
                    asCaller(
                        f.member,
                    ) { policy.set(Scope.TEAM, f.team.id, Keys.POSTMORTEM_DUE_DAYS, "5", Enforcement.NONE) }
                }
                assertFailsWith<Forbidden> {
                    asCaller(
                        f.lead,
                    ) { policy.set(Scope.TEAM, f.other.id, Keys.POSTMORTEM_DUE_DAYS, "5", Enforcement.NONE) }
                }
                assertFailsWith<Invalid> {
                    asCaller(
                        f.admin,
                    ) { policy.set(Scope.TEAM, f.team.id, Keys.POSTMORTEM_DUE_DAYS, "500", Enforcement.NONE) }
                }
                assertFailsWith<Invalid> {
                    asCaller(
                        f.admin,
                    ) { policy.set(Scope.TEAM, f.team.id, Keys.INCIDENT_PREFIX, "X", Enforcement.NONE) }
                }
            }

        @Test
        fun `multi-team values resolve to the strictest`() =
            suspendTest {
                asCaller(f.admin) { policy.set(Scope.TEAM, f.team.id, Keys.POSTMORTEM_MIN_SEVERITY, "SEV4", Enforcement.NONE) }
                asCaller(f.admin) { policy.set(Scope.TEAM, f.other.id, Keys.POSTMORTEM_MIN_SEVERITY, "SEV1", Enforcement.NONE) }
                assertEquals("SEV4", policy.effective(listOf(f.team.id, f.other.id))[Keys.POSTMORTEM_MIN_SEVERITY])
            }

        @Test
        fun `project settings apply to their teams`() =
            suspendTest {
                asCaller(f.admin) { policy.set(Scope.PROJECT, f.project.id, Keys.POSTMORTEM_DUE_DAYS, "3", Enforcement.NONE) }
                assertEquals("3", policy.effective(listOf(f.team.id))[Keys.POSTMORTEM_DUE_DAYS])
                assertEquals("7", policy.effective(listOf(f.other.id))[Keys.POSTMORTEM_DUE_DAYS])
            }

        @Test
        fun `a team lead with a read-only token changes no team setting`() =
            suspendTest {
                val readOnly = f.identity.principalForUser(f.teamAdminUser, setOf(TokenScope.READ))
                assertFailsWith<Forbidden> {
                    asCaller(readOnly) { policy.set(Scope.TEAM, f.team.id, Keys.POSTMORTEM_DUE_DAYS, "5", Enforcement.NONE) }
                }
                assertEquals("7", policy.effective(listOf(f.team.id))[Keys.POSTMORTEM_DUE_DAYS])
            }

        @Test
        fun `a project admin manages the teams of that project only`() =
            suspendTest {
                val elsewhere = asCaller(f.admin) { f.organization.createProject("Elsewhere") }

                suspend fun admin(project: UUID) =
                    User(
                        Ids.new(),
                        "pa-$project@example.com",
                        "pa",
                        OrgRole.MEMBER,
                        projectAdmin = setOf(project),
                        createdAt = Instant.now(),
                    ).also { f.users.save(it) }
                        .let(f::signedIn)
                assertFailsWith<Forbidden> {
                    asCaller(admin(elsewhere.id)) { policy.set(Scope.TEAM, f.team.id, Keys.POSTMORTEM_DUE_DAYS, "5", Enforcement.NONE) }
                }
                asCaller(admin(f.project.id)) { policy.set(Scope.TEAM, f.team.id, Keys.POSTMORTEM_DUE_DAYS, "5", Enforcement.NONE) }
                assertEquals("5", policy.effective(listOf(f.team.id))[Keys.POSTMORTEM_DUE_DAYS])
            }

        @Test
        fun `only an administrator removes an enforced setting`() =
            suspendTest {
                asCaller(f.admin) { policy.set(Scope.TEAM, f.team.id, Keys.POSTMORTEM_DUE_DAYS, "3", Enforcement.LOCKED) }
                assertFailsWith<Forbidden> { asCaller(f.lead) { policy.clear(Scope.TEAM, f.team.id, Keys.POSTMORTEM_DUE_DAYS) } }
                assertEquals("3", policy.effective(listOf(f.team.id))[Keys.POSTMORTEM_DUE_DAYS])
                asCaller(f.admin) { policy.clear(Scope.TEAM, f.team.id, Keys.POSTMORTEM_DUE_DAYS) }
                assertEquals("7", policy.effective(listOf(f.team.id))[Keys.POSTMORTEM_DUE_DAYS])
            }

        @Test
        fun `an administrator enforces a value at the team and the team lead cannot replace it`() =
            suspendTest {
                val key = Keys.POSTMORTEM_DUE_DAYS
                asCaller(f.admin) { policy.set(Scope.TEAM, f.team.id, key, "3", Enforcement.LOCKED) }
                assertFailsWith<Forbidden> { asCaller(f.lead) { policy.set(Scope.TEAM, f.team.id, key, "30", Enforcement.NONE) } }
                assertEquals("3", policy.effective(listOf(f.team.id))[key])
                asCaller(f.admin) { policy.set(Scope.TEAM, f.team.id, key, "4", Enforcement.NONE) }
                asCaller(f.lead) { policy.set(Scope.TEAM, f.team.id, key, "30", Enforcement.NONE) }
                assertEquals("30", policy.effective(listOf(f.team.id))[key])
            }

        private suspend fun may(
            by: Principal,
            key: String,
            scope: Scope = Scope.TEAM,
            id: UUID? = f.team.id,
        ) = asCaller(by) { policy.permissions(scope, id) }.getValue(key)

        @Test
        fun `a team lead edits a setting below a minimum and cannot edit it below a lock`() =
            suspendTest {
                val key = Keys.POSTMORTEM_DUE_DAYS
                asCaller(f.admin) { policy.set(Scope.ORG, null, key, "5", Enforcement.MINIMUM) }
                assertEquals(SettingPermissions(editable = true, resettable = false, requestable = true), may(f.lead, key))
                asCaller(f.lead) { policy.set(Scope.TEAM, f.team.id, key, "3", Enforcement.NONE) }
                assertEquals(SettingPermissions(editable = true, resettable = true, requestable = true), may(f.lead, key))
                asCaller(f.admin) { policy.set(Scope.ORG, null, key, "5", Enforcement.LOCKED) }
                assertEquals(SettingPermissions(editable = false, resettable = true, requestable = true), may(f.lead, key))
                assertEquals(SettingPermissions(editable = true, resettable = true, requestable = true), may(f.admin, key, Scope.ORG, null))
            }

        @Test
        fun `only the people who manage a level edit its settings, other members request a change, each setting at its own levels`() =
            suspendTest {
                val requestOnly = SettingPermissions(editable = false, resettable = false, requestable = true)
                val nothing = requestOnly.copy(requestable = false)
                val key = Keys.POSTMORTEM_DUE_DAYS
                assertEquals(nothing, may(f.viewer, key))
                assertEquals(requestOnly, may(f.member, key))
                assertEquals(requestOnly, may(f.lead, key, id = f.other.id))
                assertEquals(requestOnly, may(f.lead, key, Scope.ORG, null))
                assertEquals(nothing, may(f.admin, Keys.INCIDENT_PREFIX), "the prefix exists only for the organization")
                assertEquals(
                    SettingPermissions(editable = true, resettable = false, requestable = true),
                    may(f.admin, Keys.INCIDENT_PREFIX, Scope.ORG, null),
                )
                asCaller(f.admin) { policy.set(Scope.TEAM, f.team.id, key, "3", Enforcement.LOCKED) }
                assertEquals(requestOnly, may(f.lead, key), "an administrator enforced the value of the team")
                assertEquals(SettingPermissions(editable = true, resettable = true, requestable = true), may(f.admin, key))
            }

        @Test
        fun `a change request is decided once and an approved exception goes below the minimum`() =
            suspendTest {
                asCaller(f.admin) { policy.set(Scope.ORG, null, Keys.POSTMORTEM_MIN_SEVERITY, "SEV2", Enforcement.MINIMUM) }
                val cr =
                    asCaller(f.lead) { policy.requestChange(Scope.TEAM, f.team.id, Keys.POSTMORTEM_MIN_SEVERITY, "SEV1", "Only outages") }
                asCaller(f.admin) { policy.decide(cr.id, true, "OK") }
                assertFailsWith<Invalid> { asCaller(f.admin) { policy.decide(cr.id, false, "Changed my mind") } }
                assertEquals("SEV1", policy.effective(listOf(f.team.id))[Keys.POSTMORTEM_MIN_SEVERITY])
                assertEquals("SEV2", policy.effective(listOf(f.other.id))[Keys.POSTMORTEM_MIN_SEVERITY])
            }

        @Test
        fun `the minimum keeps agent writes off for each team and for an alert of two teams`() =
            suspendTest {
                asCaller(f.admin) { policy.set(Scope.ORG, null, Keys.MCP_WRITE, "false", Enforcement.MINIMUM) }
                assertFailsWith<SettingLocked> {
                    asCaller(f.lead) { policy.set(Scope.TEAM, f.team.id, Keys.MCP_WRITE, "true", Enforcement.NONE) }
                }
                asCaller(f.admin) { policy.clear(Scope.ORG, null, Keys.MCP_WRITE) }
                asCaller(f.admin) { policy.set(Scope.TEAM, f.team.id, Keys.MCP_WRITE, "true", Enforcement.NONE) }
                assertEquals("true", policy.effective(listOf(f.team.id))[Keys.MCP_WRITE])
                assertEquals("false", policy.effective(listOf(f.team.id, f.other.id))[Keys.MCP_WRITE])
            }

        @Test
        fun `a viewer reads the settings and the change requests of a team, and an integration that only sends alerts does not`() =
            suspendTest {
                asCaller(f.lead) { policy.set(Scope.TEAM, f.team.id, Keys.POSTMORTEM_DUE_DAYS, "5", Enforcement.NONE) }
                val cr = asCaller(f.lead) { policy.requestChange(Scope.TEAM, f.team.id, Keys.MCP_WRITE, "true", "Our agent writes") }
                asCaller(f.viewer) {
                    assertEquals(
                        "5",
                        policy.effectiveAt(Scope.TEAM, f.team.id).single { it.key == Keys.POSTMORTEM_DUE_DAYS }.value,
                    )
                    assertEquals(listOf("5"), policy.raw(Scope.TEAM, f.team.id).map { it.value })
                    assertEquals(listOf(cr), policy.changeRequests(null))
                }
                val grafana = Principal.integration("grafana")
                assertFailsWith<Forbidden> { asCaller(grafana) { policy.effectiveAt(Scope.TEAM, f.team.id) } }
                assertFailsWith<Forbidden> { asCaller(grafana) { policy.raw(Scope.TEAM, f.team.id) } }
                assertFailsWith<Forbidden> { asCaller(grafana) { policy.changeRequests(null) } }
            }

        @Test
        fun `a person asks for the settings of a team or a project that does not exist and gets not found`() =
            suspendTest {
                for (scope in listOf(Scope.TEAM, Scope.PROJECT)) {
                    assertFailsWith<NotFound> { asCaller(f.viewer) { policy.effectiveAt(scope, Ids.new()) } }
                    assertFailsWith<NotFound> { asCaller(f.viewer) { policy.raw(scope, Ids.new()) } }
                }
                assertEquals("7", policy.effective(listOf(Ids.new()))[Keys.POSTMORTEM_DUE_DAYS], "work on a deleted team gets the defaults")
            }
    }
