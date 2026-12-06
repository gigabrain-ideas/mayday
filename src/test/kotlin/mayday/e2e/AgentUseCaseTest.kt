package mayday.e2e

import com.microsoft.playwright.Locator
import com.microsoft.playwright.Page
import com.microsoft.playwright.options.AriaRole
import kotlinx.coroutines.runBlocking
import mayday.agents.domain.model.AgentAction
import mayday.agents.domain.model.AgentRun
import mayday.agents.domain.model.INTERNAL_AGENT_ID
import mayday.agents.domain.model.RunStatus
import mayday.agents.domain.model.RunTrigger
import mayday.agents.domain.model.SubjectKind
import mayday.alerting.domain.model.AlertSignal
import mayday.organization.domain.model.OrgRole
import mayday.organization.domain.model.Principal
import mayday.organization.domain.model.TokenScope
import mayday.organization.domain.services.asCaller
import mayday.policy.domain.model.Enforcement
import mayday.policy.domain.model.Keys
import mayday.policy.domain.model.Scope
import mayday.shared.domain.model.Actor
import mayday.shared.domain.model.Ids
import mayday.shared.domain.model.Severity
import org.springframework.test.context.TestPropertySource
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals

/** Agents acknowledge and close alerts within the rules that people set, and people confirm the rest. See docs/testing.md#use-case-tests. */
@TestPropertySource(properties = ["mayday.test.context=e2e-agents"])
class AgentUseCaseTest : BrowserContract() {
    @Test
    fun `7 an agent acknowledges an alert and a person still acknowledges it`() {
        val title = unique("Queue backlog grows")
        val alert =
            runBlocking {
                val a =
                    asCaller(
                        principal("admin"),
                    ) { alertService.ingest(AlertSignal(title, Severity.SEV3, listOf("checkout"), source = "prometheus")) }.alert
                val agent =
                    Principal(
                        Actor.Agent(Ids.new(), "Mayday agent"),
                        null,
                        OrgRole.MEMBER,
                        setOf(TokenScope.READ, TokenScope.WRITE),
                        Ids.new(),
                    )
                asCaller(agent) { alertService.acknowledge(a.id) }
            }
        signIn()
        page.navigate("/alerts/${alert.id}")

        val waiting = page.getByText("By an agent · waiting for a person")
        assertThat(waiting).isVisible()
        button("Acknowledge").click()

        assertThat(waiting).hasCount(0)
        assertThat(page.getByRole(AriaRole.BUTTON, Page.GetByRoleOptions().setName("Acknowledge"))).hasCount(0)
    }

    @Test
    fun `8 a team owner approves a runbook, an agent closes its alert alone, and a person confirms any other agent close`() {
        val source = unique("disk-exporter").replace(' ', '-')
        signIn()
        openOnCall("Checkout")
        val runbooks = card("Runbooks for agents")
        runbooks.getByRole(AriaRole.BUTTON, Locator.GetByRoleOptions().setName("New runbook")).click()
        val title = unique("Disk full on db hosts")
        page.getByPlaceholder("Disk full on a database host").fill(title)
        page.locator("textarea").fill("1. Delete log files older than 7 days.\n2. Verify that disk use is below 80%.")
        page.getByPlaceholder("prometheus").fill(source)
        button("Save draft").click()
        val row = runbooks.locator("div.px-4").filter(Locator.FilterOptions().setHasText(title))
        assertThat(row.getByText("Draft", Locator.GetByTextOptions().setExact(true))).isVisible()
        row.getByRole(AriaRole.BUTTON, Locator.GetByRoleOptions().setName("Approve")).click()
        assertThat(row.getByText("Approved for agents")).isVisible()
        val blocked =
            runbooks
                .getByRole(
                    AriaRole.STATUS,
                ).filter(Locator.FilterOptions().setHasText("Agents cannot follow the approved runbooks of this team alone"))
        assertThat(blocked).isVisible()
        assertThat(blocked).containsText("Mayday starts no runbook run")
        runBlocking {
            asCaller(
                principal("admin"),
            ) { policyService.set(Scope.TEAM, team.id, Keys.AGENT_AUTO_REMEDIATION, "true", Enforcement.NONE) }
        }
        try {
            assertThat(blocked).hasCount(0)

            val agent = Actor.Agent(Ids.new(), "Mayday agent")
            val agentPrincipal = Principal(agent, null, OrgRole.MEMBER, setOf(TokenScope.READ, TokenScope.WRITE), Ids.new())
            val (covered, other) =
                runBlocking {
                    val rb = asCaller(principal("viewer")) { runbookQueries.list(team.id) }.single { it.title == title }

                    suspend fun fire(
                        t: String,
                        src: String,
                    ) = asCaller(principal("admin")) {
                        alertService.ingest(AlertSignal(t, Severity.SEV3, listOf("checkout"), source = src))
                    }.alert
                    val covered = fire(unique("Disk 95% on db-1"), source)
                    runRepository.save(
                        AgentRun(
                            Ids.new(),
                            agent.id,
                            agent.name,
                            AgentAction.ANALYZE,
                            SubjectKind.ALERT,
                            covered.id,
                            covered.title,
                            RunStatus.RUNNING,
                            RunTrigger.AUTO,
                            Actor.system,
                            createdAt = Instant.now(),
                            alertId = covered.id,
                            runbookId = rb.id,
                        ),
                        null,
                    )
                    asCaller(agentPrincipal) { alertService.resolve(covered.id, "Old logs deleted. Disk at 40%.") }
                    val other = fire(unique("Latency high on api"), "grafana")
                    asCaller(agentPrincipal) { alertService.resolve(other.id, "Looks fine now.") }
                    covered to other
                }

            page.navigate("/alerts/${covered.id}")
            assertThat(page.getByText("Resolved under an approved runbook", Page.GetByTextOptions().setExact(true))).isVisible()
            assertThat(page.getByRole(AriaRole.BUTTON, Page.GetByRoleOptions().setName("Acknowledge"))).hasCount(0)

            page.navigate("/alerts/${other.id}")
            val waiting = page.getByText("Resolved by an agent · waiting for a person", Page.GetByTextOptions().setExact(true))
            assertThat(waiting).isVisible()
            button("Acknowledge").click()
            assertThat(waiting).hasCount(0)
            assertThat(card("History")).containsText("Acknowledged.")
        } finally {
            runBlocking { asCaller(principal("admin")) { policyService.clear(Scope.TEAM, team.id, Keys.AGENT_AUTO_REMEDIATION) } }
        }
    }

    @Test
    fun `18 a run link in the agent settings opens the alert inside the app`() {
        val title = unique("Memory leak on api")
        val alert =
            runBlocking {
                val a =
                    asCaller(
                        principal("admin"),
                    ) { alertService.ingest(AlertSignal(title, Severity.SEV4, listOf("checkout"))) }.alert
                runRepository.save(
                    AgentRun(
                        Ids.new(),
                        INTERNAL_AGENT_ID,
                        "Mayday agent",
                        AgentAction.ANALYZE,
                        SubjectKind.ALERT,
                        a.id,
                        a.title,
                        RunStatus.SUCCEEDED,
                        RunTrigger.AUTO,
                        Actor.system,
                        createdAt = Instant.now(),
                        alertId = a.id,
                    ),
                    null,
                )
                a
            }
        signIn()
        page.navigate("/settings/agents")
        page.evaluate("() => { window.sameApp = true }")
        card("Recent runs").getByRole(AriaRole.LINK, Locator.GetByRoleOptions().setName(title)).click()

        assertThat(page.getByRole(AriaRole.HEADING, Page.GetByRoleOptions().setName(title))).isVisible()
        assertEquals("/alerts/${alert.id}", java.net.URI(page.url()).path)
        assertEquals(true, page.evaluate("() => window.sameApp === true"), "the app did not load again")
    }
}
