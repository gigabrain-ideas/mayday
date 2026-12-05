package mayday.policy.domain.primary

import mayday.ComponentTest
import mayday.Fixture
import mayday.agents.domain.secondary.ToolCatalog
import mayday.alerting.domain.primary.Alerts
import mayday.incidents.domain.primary.Incidents
import mayday.organization.domain.primary.Identity
import mayday.organization.domain.services.asCaller
import mayday.policy.domain.model.Enforcement
import mayday.policy.domain.model.Keys
import mayday.policy.domain.model.Scope
import mayday.policy.domain.model.SettingLocked
import mayday.shared.application.mcp.MaydayTools
import mayday.shared.domain.model.Forbidden
import mayday.shared.domain.model.Invalid
import mayday.suspendTest
import org.springframework.beans.factory.annotation.Autowired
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
        private val tools: ToolCatalog,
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
                asCaller(f.admin) { policy.set(Scope.ORG, "org", Keys.POSTMORTEM_MIN_SEVERITY, "SEV2", Enforcement.MINIMUM) }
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
                asCaller(f.admin) { policy.set(Scope.ORG, "org", Keys.AGENT_AUTO_ANALYSIS, "false", Enforcement.LOCKED) }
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
    }
