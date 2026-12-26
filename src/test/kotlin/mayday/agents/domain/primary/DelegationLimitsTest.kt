package mayday.agents.domain.primary

import mayday.ComponentTest
import mayday.Fixture
import mayday.agents.domain.model.Agent
import mayday.agents.domain.model.AgentAction
import mayday.agents.domain.model.AgentInput
import mayday.agents.domain.model.SubjectKind
import mayday.agents.domain.primary.AgentInvocation
import mayday.agents.domain.primary.AgentRuns
import mayday.agents.domain.primary.Agents
import mayday.alerting.domain.primary.Alerts
import mayday.eventually
import mayday.incidents.domain.model.NewIncident
import mayday.incidents.domain.primary.Incidents
import mayday.organization.domain.model.Principal
import mayday.organization.domain.model.TokenScope
import mayday.organization.domain.primary.Identity
import mayday.organization.domain.primary.agentSignIn
import mayday.organization.domain.primary.delegatedSignIn
import mayday.organization.domain.services.asCaller
import mayday.policy.domain.model.Enforcement
import mayday.policy.domain.model.Keys
import mayday.policy.domain.model.Scope
import mayday.shared.domain.model.Forbidden
import mayday.shared.domain.model.Severity
import mayday.shared.domain.model.Unauthenticated
import mayday.suspendTest
import org.springframework.beans.factory.annotation.Autowired
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** Delegated tokens give the agent only what the run needs, and only while the run is active. */
@ComponentTest
class DelegationLimitsTest
    @Autowired
    constructor(
        private val agents: Agents,
        private val f: Fixture,
        private val agentRuns: AgentRuns,
        private val invocation: AgentInvocation,
        private val alerts: Alerts,
        private val identity: Identity,
        private val incidents: Incidents,
    ) {
        private suspend fun patchRunBy(person: Principal): Triple<UUID, String, Agent> {
            val creds =
                asCaller(f.admin) {
                    agents.create(
                        AgentInput(
                            "Fixer",
                            endpointUrl = "https://agent.example.com/hook",
                            actions = setOf(AgentAction.PATCH),
                            clientId = "fixer",
                        ),
                    )
                }
            val i =
                asCaller(
                    f.member,
                ) { incidents.declare(NewIncident("Checkout down", severity = Severity.SEV2, teamIds = listOf(f.team.id))) }
            val run = asCaller(person) { invocation.invoke(AgentAction.PATCH, SubjectKind.INCIDENT, i.id, creds.agent.id, "") }
            eventually { f.dispatcher.sent.isNotEmpty() }
            return Triple(
                run.id,
                f.delegations.delegationOf(
                    f.dispatcher.sent
                        .single()
                        .second.delegatedToken!!,
                ),
                creds.agent,
            )
        }

        @Test
        fun `a run started by an administrator does not give the agent the admin scope`() =
            suspendTest {
                val (_, delegation, _) = patchRunBy(f.admin)
                assertEquals(
                    setOf(TokenScope.READ, TokenScope.WRITE),
                    f.delegations.exchanges
                        .single()
                        .scopes,
                    "the run asks only for read and write",
                )
                val p = identity.delegatedSignIn(f.adminUser, delegation, TokenScope.entries.toSet())
                assertTrue(p.scopes.all { it == TokenScope.READ || it == TokenScope.WRITE }, "delegated scopes: ${p.scopes}")
                assertFailsWith<Forbidden> { asCaller(p) { f.policy.set(Scope.ORG, null, Keys.MCP_WRITE, "true", Enforcement.NONE) } }
            }

        @Test
        fun `the delegated token stops working when its run is finished`() =
            suspendTest {
                val (runId, delegation, agent) = patchRunBy(f.member)
                identity.delegatedSignIn(f.memberUser, delegation)
                asCaller(identity.agentSignIn(agent)) { agentRuns.complete(runId, true, "PR opened", "") }
                assertFailsWith<Unauthenticated> { identity.delegatedSignIn(f.memberUser, delegation) }
            }

        @Test
        fun `an agent follows live events with its run token and the events stop when the run is finished`() =
            suspendTest {
                val (runId, delegation, agent) = patchRunBy(f.member)
                val p = identity.delegatedSignIn(f.memberUser, delegation)
                asCaller(p) { identity.requireLiveAccess() }
                asCaller(identity.agentSignIn(agent)) { agentRuns.complete(runId, true, "PR opened", "") }
                assertFailsWith<Unauthenticated> { asCaller(p) { identity.requireLiveAccess() } }
            }
    }
