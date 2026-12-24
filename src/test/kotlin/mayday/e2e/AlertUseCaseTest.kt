package mayday.e2e

import com.microsoft.playwright.Locator
import com.microsoft.playwright.Page
import com.microsoft.playwright.Route
import com.microsoft.playwright.options.AriaRole
import com.microsoft.playwright.options.RequestOptions
import kotlinx.coroutines.runBlocking
import mayday.alerting.domain.model.AlertSignal
import mayday.alerting.domain.model.AlertStatus
import mayday.incidents.domain.model.NewIncident
import mayday.oncall.domain.model.EscalationLevel
import mayday.oncall.domain.model.EscalationPolicyInput
import mayday.oncall.domain.model.EscalationTarget
import mayday.oncall.domain.model.TargetKind
import mayday.oncall.domain.secondary.inmemory.RecordingPager
import mayday.organization.domain.services.asCaller
import mayday.shared.domain.model.Actor
import mayday.shared.domain.model.Ids
import mayday.shared.domain.model.Severity
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.context.TestPropertySource
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals

/** Monitoring tools raise alerts, and the alert pages and lists follow them live. */
@TestPropertySource(properties = ["mayday.test.context=e2e-alerts"])
class AlertUseCaseTest
    @Autowired
    constructor(
        private val pager: RecordingPager,
    ) : BrowserContract() {
        @Test
        fun `3 a monitoring tool raises an alert and responders see it`() {
            signIn()
            val title = unique("Disk 91% full on db-1")
            val res =
                page.request().post(
                    "/api/v1/alerts",
                    RequestOptions
                        .create()
                        .setHeader("Authorization", "Bearer ${token("admin")}")
                        .setData(mapOf("title" to title, "severity" to "SEV4", "team" to "checkout", "source" to "prometheus")),
                )
            assertEquals(201, res.status(), res.text())

            page.navigate("/alerts")
            val row = page.getByRole(AriaRole.ROW).filter(Locator.FilterOptions().setHasText(title))
            assertThat(row).containsText("Firing")
            row.click()
            assertThat(page.getByRole(AriaRole.HEADING, Page.GetByRoleOptions().setName(title))).isVisible()
            assertThat(card("Details").getByText("prometheus")).isVisible()
        }

        @Test
        fun `10 the firing badge follows new alerts and no tab asks the server for the count`() {
            fun fire() =
                runBlocking {
                    asCaller(principal("admin")) { alertService.ingest(AlertSignal(unique("CPU high"), Severity.SEV4, listOf("checkout"))) }
                }
            fire()
            signIn()
            val badge = page.locator("aside span[aria-label$=' firing']")
            assertThat(badge).isVisible()
            page.waitForTimeout(500.0)
            val counts =
                java.util.concurrent.atomic
                    .AtomicInteger()
            page.onRequest { if (it.url().endsWith("/CountAlerts")) counts.incrementAndGet() }
            val before = badge.getAttribute("aria-label")!!.substringBefore(' ').toInt()
            fire()

            assertThat(badge).hasAttribute("aria-label", "${before + 1} firing")
            assertEquals(0, counts.get(), "the count comes with the event")
        }

        @Test
        fun `12 an open alert page marks a failed page, also one that fails before the live stream of the page connects`() {
            val esc = escalationService
            val policy =
                runBlocking {
                    asCaller(principal("admin")) {
                        esc.create(
                            EscalationPolicyInput(
                                team.id,
                                unique("E2E paging"),
                                teamDefault = true,
                                levels = List(2) { EscalationLevel(5, listOf(EscalationTarget(TargetKind.USER, userOf("lead").id))) },
                            ),
                        )
                    }
                }
            try {
                val alert =
                    runBlocking {
                        asCaller(
                            principal("admin"),
                        ) { alertService.ingest(AlertSignal(unique("Payments 500s"), Severity.SEV2, listOf("checkout"))) }.alert
                    }
                signIn()
                val connecting = CopyOnWriteArrayList<Route>()
                page.route("**/mayday.v1.EventService/Subscribe") { connecting += it }
                page.navigate("/alerts/${alert.id}")
                val escalation = card("Escalation")
                assertThat(escalation.getByText("Level 1", Locator.GetByTextOptions().setExact(true))).isVisible()
                page.waitForCondition { connecting.isNotEmpty() }
                pager.fail = true
                runBlocking { asCaller(principal("admin")) { esc.escalateNow(alert.id) } }
                page.unroute("**/mayday.v1.EventService/Subscribe")
                connecting.forEach { it.resume() }

                assertThat(escalation.getByText("Not delivered")).isVisible()
            } finally {
                pager.fail = false
                // History keeps the policy that paged, so the test only stops it being the team default.
                runBlocking {
                    asCaller(principal("admin")) {
                        esc.update(policy.id, EscalationPolicyInput(name = policy.name, levels = policy.levels, teamDefault = false), null)
                    }
                }
            }
        }

        @Test
        fun `19 open lists show new and changed rows from the live event without loading the list again`() {
            signIn()
            page.navigate("/alerts")
            assertThat(page.getByRole(AriaRole.HEADING, Page.GetByRoleOptions().setName("Alerts"))).isVisible()
            page.waitForTimeout(800.0)
            val lists =
                java.util.concurrent.atomic
                    .AtomicInteger()
            page.onRequest { if (it.url().endsWith("/ListAlerts") || it.url().endsWith("/ListIncidents")) lists.incrementAndGet() }
            val title = unique("Queue backlog")
            val alert =
                runBlocking {
                    asCaller(
                        principal("admin"),
                    ) { alertService.ingest(AlertSignal(title, Severity.SEV4, listOf("checkout"))) }.alert
                }
            assertThat(page.getByText(title)).isVisible()
            runBlocking { asCaller(principal("admin")) { alertService.acknowledge(alert.id) } }
            assertThat(
                page
                    .locator(
                        "tr",
                    ).filter(Locator.FilterOptions().setHasText(title))
                    .getByText("Acknowledged", Locator.GetByTextOptions().setExact(false)),
            ).isVisible()
            runBlocking { asCaller(principal("admin")) { alertService.resolve(alert.id) } }
            assertThat(page.getByText(title)).hasCount(0)
            assertEquals(0, lists.get(), "the alert list patched itself from the events")

            page.navigate("/incidents")
            assertThat(page.getByRole(AriaRole.HEADING, Page.GetByRoleOptions().setName("Incidents"))).isVisible()
            page.waitForTimeout(800.0)
            lists.set(0)
            val incident = unique("Payments slow")
            runBlocking {
                asCaller(
                    principal("admin"),
                ) { incidentService.declare(NewIncident(incident, severity = Severity.SEV3, teamIds = listOf(team.id))) }
            }
            assertThat(page.getByText(incident)).isVisible()
            assertEquals(0, lists.get(), "the lists patched themselves from the events")
        }

        @Test
        fun `29 a responder goes back in the history to another alert, and the buttons of the previous alert are gone while it loads`() {
            val (first, second) =
                runBlocking {
                    asCaller(principal("admin")) {
                        List(2) { alertService.ingest(AlertSignal(unique("Cache misses $it"), Severity.SEV4, listOf("checkout"))).alert }
                    }
                }
            signIn()
            val alerts = page.getByRole(AriaRole.LINK, Page.GetByRoleOptions().setName("Alerts")).first()
            for (alert in listOf(first, second)) {
                alerts.click()
                page.getByText(alert.title).click()
                assertThat(page.getByRole(AriaRole.HEADING, Page.GetByRoleOptions().setName(alert.title))).isVisible()
            }

            val loading = CopyOnWriteArrayList<Route>()
            page.route("**/mayday.v1.AlertService/GetAlert") { loading += it }
            // The history menu of the back button goes back two pages at one time.
            page.evaluate("() => history.go(-2)")
            page.waitForCondition { loading.isNotEmpty() }
            assertThat(page.getByRole(AriaRole.HEADING, Page.GetByRoleOptions().setName(second.title))).hasCount(0)
            assertThat(button("Acknowledge", exact = true)).hasCount(0)

            page.unroute("**/mayday.v1.AlertService/GetAlert")
            loading.forEach { it.resume() }
            assertThat(page.getByRole(AriaRole.HEADING, Page.GetByRoleOptions().setName(first.title))).isVisible()
            page.waitForResponse("**/mayday.v1.AlertService/AcknowledgeAlert") { button("Acknowledge", exact = true).click() }

            val status = runBlocking { asCaller(principal("admin")) { listOf(first, second).map { alertQueries.get(it.id).status } } }
            assertEquals(listOf(AlertStatus.ACKNOWLEDGED, AlertStatus.FIRING), status, "only the alert on the screen is acknowledged")
        }

        @Test
        fun `30 a responder opens an alert that the monitoring tool closed and sees for whom an agent worked on it`() {
            val title = unique("Queue is full")
            val lead = userOf("lead")
            val agent = principal("lead").copy(actor = Actor.Agent(Ids.new(), "Ops bot", onBehalfOf = lead.id))
            val signal = AlertSignal(title, Severity.SEV4, listOf("checkout"), source = "prometheus", fingerprint = title)
            val alert =
                runBlocking {
                    val firing = asCaller(principal("admin")) { alertService.ingest(signal).alert }
                    asCaller(agent) { alertService.addUpdate(firing.id, "The queue drains.") }
                    asCaller(principal("admin")) { alertService.ingest(signal.copy(status = AlertStatus.RESOLVED)).alert }
                }
            signIn()
            val refused = CopyOnWriteArrayList<String>()
            page.onResponse { if (it.url().endsWith("/ListUsers")) it.headers()["grpc-message"]?.let(refused::add) }
            page.navigate("/alerts/${alert.id}")
            assertThat(detailRow(card("Details"), "Resolved by")).containsText("prometheus")
            assertThat(card("History").getByText("for ${lead.name}")).isVisible()
            assertEquals(emptyList(), refused.toList(), "a refused lookup leaves each name that it asked for as …")
        }
    }
