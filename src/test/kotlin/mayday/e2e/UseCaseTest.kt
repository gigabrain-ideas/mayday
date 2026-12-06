package mayday.e2e

import com.microsoft.playwright.Locator
import com.microsoft.playwright.Page
import com.microsoft.playwright.Route
import com.microsoft.playwright.options.AriaRole
import com.microsoft.playwright.options.RequestOptions
import com.microsoft.playwright.options.SelectOption
import kotlinx.coroutines.runBlocking
import mayday.agents.domain.model.AgentAction
import mayday.agents.domain.model.AgentRun
import mayday.agents.domain.model.INTERNAL_AGENT_ID
import mayday.agents.domain.model.RunStatus
import mayday.agents.domain.model.RunTrigger
import mayday.agents.domain.model.SubjectKind
import mayday.alerting.domain.model.AlertSignal
import mayday.api.v1.ReportRequest
import mayday.incidents.domain.model.IncidentFilter
import mayday.incidents.domain.model.NewIncident
import mayday.oncall.domain.model.EscalationLevel
import mayday.oncall.domain.model.EscalationPolicyInput
import mayday.oncall.domain.model.EscalationTarget
import mayday.oncall.domain.model.ScheduleInput
import mayday.oncall.domain.model.ScheduleRotation
import mayday.oncall.domain.model.TargetKind
import mayday.oncall.domain.secondary.inmemory.RecordingPager
import mayday.organization.domain.model.OrgRole
import mayday.organization.domain.model.Principal
import mayday.organization.domain.model.TeamRole
import mayday.organization.domain.model.TokenScope
import mayday.organization.domain.model.User
import mayday.organization.domain.services.asCaller
import mayday.policy.domain.model.Enforcement
import mayday.policy.domain.model.Keys
import mayday.policy.domain.model.Scope
import mayday.shared.domain.model.Actor
import mayday.shared.domain.model.ActorKind
import mayday.shared.domain.model.DomainEvent
import mayday.shared.domain.model.Ids
import mayday.shared.domain.model.Severity
import mayday.shared.domain.secondary.EventBus
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.context.TestPropertySource
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals

/** The main flows of work, as a user does them in the web interface. See docs/testing.md#use-case-tests. */
@TestPropertySource(properties = ["mayday.test.context=e2e-use-cases"])
class UseCaseTest
    @Autowired
    constructor(
        private val pager: RecordingPager,
    ) : BrowserContract() {
        @Test
        fun `1 an administrator creates a team with no people`() {
            signIn()
            val name = unique("Payments API")
            createTeam(name)

            openOnCall(name)
            assertThat(card("Members").getByText("No members")).isVisible()
        }

        @Test
        fun `2 an administrator creates a team with three people`() {
            signIn()
            val people = List(3) { unique("responder${it + 1}").replace(' ', '-') + "@example.com" }
            page.navigate("/settings/users")
            for (email in people) {
                page.getByPlaceholder("email@company.com").fill(email)
                button("Add user").click()
                assertThat(page.getByRole(AriaRole.CELL, Page.GetByRoleOptions().setName(email))).isVisible()
            }
            val name = unique("Search")
            createTeam(name)

            openOnCall(name)
            val members = card("Members")
            for (email in people) {
                members.getByRole(AriaRole.COMBOBOX, Locator.GetByRoleOptions().setName("Add member")).fill(email)
                members.getByRole(AriaRole.OPTION, Locator.GetByRoleOptions().setName("${email.substringBefore('@')} · $email")).click()
                assertThat(members.getByText(email, Locator.GetByTextOptions().setExact(true))).isVisible()
            }
            assertThat(members.getByRole(AriaRole.COMBOBOX, Locator.GetByRoleOptions().setName(Regex("^Role of ").toPattern()))).hasCount(3)
        }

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
        fun `4 a declared incident raises an alert for the incident`() {
            signIn()
            val title = unique("Checkout returns errors")
            declareIncident(title, "Checkout")

            val linked = card("Alerts")
            assertThat(linked).isVisible()
            assertThat(linked.getByRole(AriaRole.LINK)).hasCount(1)
            assertThat(linked.getByRole(AriaRole.LINK)).containsText("Firing")
            linked.getByRole(AriaRole.LINK).click()
            assertThat(card("Incident").getByText(title)).isVisible()
        }

        @Test
        fun `5 a responder acknowledges an incident and it shows as acknowledged`() {
            signIn()
            declareIncident(unique("Login is slow"), "Checkout")
            val details = card("Details")
            assertThat(detailRow(details, "Acknowledged")).containsText("—")

            page.getByRole(AriaRole.COMBOBOX, Page.GetByRoleOptions().setName("Status")).selectOption("IDENTIFIED")

            assertThat(page.getByText("Identified", Page.GetByTextOptions().setExact(true)).first()).isVisible()
            assertThat(detailRow(details, "Acknowledged")).not().containsText("—")
            assertThat(detailRow(details, "Time to acknowledge")).not().containsText("—")
            assertThat(page.getByText("Status changed", Page.GetByTextOptions().setExact(false)).first()).isVisible()

            card("Alerts").getByRole(AriaRole.LINK).click()
            assertThat(page.getByRole(AriaRole.BUTTON, Page.GetByRoleOptions().setName("Acknowledge"))).hasCount(0)
            assertThat(card("History")).containsText("Acknowledged.")
        }

        @Test
        fun `6 the on-call page shows who is on call in every team`() {
            signIn()
            val sre = userOf("admin")
            runBlocking {
                val admin = principal("admin")
                asCaller(admin) { identityService.setTeamMember(other.id, sre.id, TeamRole.MEMBER) }
                val start = Instant.now().minus(1, ChronoUnit.HOURS)
                asCaller(admin) {
                    onCallService.create(
                        ScheduleInput(
                            listOf(team.id),
                            unique("Checkout primary"),
                            rotations = listOf(ScheduleRotation(startsAt = start, participants = listOf(userOf("lead").id))),
                        ),
                    )
                }
                asCaller(admin) {
                    onCallService.create(
                        ScheduleInput(
                            listOf(other.id),
                            unique("SRE primary"),
                            rotations = listOf(ScheduleRotation(startsAt = start, participants = listOf(sre.id))),
                        ),
                    )
                }
            }
            page.navigate("/oncall")

            assertThat(page.getByRole(AriaRole.COMBOBOX, Page.GetByRoleOptions().setName("Team"))).hasValue("")
            assertThat(nowCard("Checkout · Checkout primary")).containsText("lead")
            assertThat(nowCard("SRE · SRE primary")).containsText("Admin Example")
        }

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
        fun `9 a person past the first 500 users shows by name and can join a team`() {
            val late = unique("zzz-late").replace(' ', '-') + "@example.com"
            val title = unique("Payments time out")
            runBlocking {
                repeat(501) {
                    userRepository.save(
                        User(Ids.new(), "zz-bulk-${unique("$it").replace(' ', '-')}@example.com", "Bulk $it", createdAt = Instant.now()),
                    )
                }
                val person = User(Ids.new(), late, "Zed Late", createdAt = Instant.now())
                userRepository.save(person)
                asCaller(principal("admin")) {
                    incidentService.declare(
                        NewIncident(title, severity = Severity.SEV3, teamIds = listOf(team.id), commanderId = person.id),
                    )
                }
            }
            signIn()
            page.navigate("/incidents")
            assertThat(page.getByRole(AriaRole.ROW).filter(Locator.FilterOptions().setHasText(title))).containsText("Zed Late")

            openOnCall("Checkout")
            val members = card("Members")
            members.getByRole(AriaRole.COMBOBOX, Locator.GetByRoleOptions().setName("Add member")).fill("zzz-late")
            members.getByRole(AriaRole.OPTION, Locator.GetByRoleOptions().setName("Zed Late · $late")).click()
            assertThat(members.getByText(late, Locator.GetByTextOptions().setExact(true))).isVisible()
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
        fun `11 an open incident page shows a change that its live stream missed`() {
            signIn()
            val title = unique("Search is down")
            declareIncident(title, "Checkout")
            val renamed = unique("Search index is down")
            runBlocking {
                val inc = asCaller(principal("admin")) { incidentQueries.list(IncidentFilter(query = title), null, 1) }.items.single()
                incidentRepository.save(inc.copy(title = renamed, version = inc.version + 1), inc.version)
                eventBus.publish(DomainEvent(EventBus.RESYNC, null, Instant.now()))
            }

            assertThat(page.getByRole(AriaRole.HEADING, Page.GetByRoleOptions().setName(renamed))).isVisible()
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
        fun `13 an incident page keeps the incident when a live reload fails`() {
            signIn()
            val title = unique("Orders are slow")
            declareIncident(title, "Checkout")
            page.route(
                "**/mayday.v1.IncidentService/GetIncident",
            ) {
                it.fulfill(
                    com.microsoft.playwright.Route
                        .FulfillOptions()
                        .setStatus(503),
                )
            }
            runBlocking {
                val inc = asCaller(principal("admin")) { incidentQueries.list(IncidentFilter(query = title), null, 1) }.items.single()
                asCaller(principal("admin")) { incidentService.addEntry(inc.id, "Orders queue grows.") }
            }

            assertThat(page.getByText("Orders queue grows.")).isVisible()
            assertThat(page.getByRole(AriaRole.HEADING, Page.GetByRoleOptions().setName(title))).isVisible()
            assertThat(page.getByText("Incident not found")).hasCount(0)
        }

        @Test
        fun `14 a responder keeps the typed update when posting it fails`() {
            val alert =
                runBlocking {
                    asCaller(
                        principal("admin"),
                    ) { alertService.ingest(AlertSignal(unique("Cache misses"), Severity.SEV4, listOf("checkout"))) }.alert
                }
            signIn()
            page.navigate("/alerts/${alert.id}")
            page.route(
                "**/mayday.v1.AlertService/AddAlertUpdate",
            ) {
                it.fulfill(
                    com.microsoft.playwright.Route
                        .FulfillOptions()
                        .setStatus(503),
                )
            }
            val text = page.getByPlaceholder("Add a note")
            text.fill("Restarted cache-2. Misses drop.")
            button("Post").click()

            assertThat(page.locator("[aria-live=polite] svg.text-destructive")).isVisible()
            assertThat(text).hasValue("Restarted cache-2. Misses drop.")
        }

        @Test
        fun `15 a failed load of more incidents shows the error`() {
            val prefix = unique("Batch job late").replace(' ', '-')
            runBlocking {
                repeat(51) {
                    asCaller(principal("admin")) {
                        incidentService.declare(NewIncident("$prefix $it", severity = Severity.SEV4, teamIds = listOf(team.id)))
                    }
                }
            }
            signIn()
            page.navigate("/incidents?q=$prefix")
            val more = button("Load more")
            assertThat(more).isVisible()
            page.route(
                "**/mayday.v1.IncidentService/ListIncidents",
            ) {
                it.fulfill(
                    com.microsoft.playwright.Route
                        .FulfillOptions()
                        .setStatus(503),
                )
            }
            more.click()

            assertThat(page.locator("[aria-live=polite] svg.text-destructive")).isVisible()
            assertThat(more).isVisible()
        }

        @Test
        fun `16 an administrator deletes a project and the browser asks before it closes the tab while the delete waits for undo`() {
            signIn()
            page.navigate("/settings/directory")
            val name = unique("Legacy billing")
            page.getByPlaceholder("New project name").fill(name)
            card("Projects").getByRole(AriaRole.BUTTON, Locator.GetByRoleOptions().setName("Add")).click()
            val row = card("Projects").locator("div.px-4").filter(Locator.FilterOptions().setHasText(name))
            row.getByRole(AriaRole.BUTTON, Locator.GetByRoleOptions().setName("Delete project")).click()
            assertThat(button("Undo")).isVisible()
            val dialogs = CopyOnWriteArrayList<String>()
            page.onDialog {
                dialogs += it.type()
                it.dismiss()
            }

            page.close(Page.CloseOptions().setRunBeforeUnload(true))
            // A dismissed dialog keeps the page open. With no dialog the page closes and the wait fails.
            page.waitForCondition { dialogs.isNotEmpty() }
            assertEquals(listOf("beforeunload"), dialogs.toList())
        }

        @Test
        fun `17 a custom report covers whole days in the time zone of the browser`() {
            useTimeZone("America/New_York")
            signIn()
            val requests = CopyOnWriteArrayList<ReportRequest>()
            page.onRequest { r ->
                if (r.url().endsWith("/GetReport")) {
                    r.postDataBuffer()?.let {
                        requests +=
                            ReportRequest.parseFrom(it.copyOfRange(5, it.size))
                    }
                }
            }
            page.navigate("/reports?period=custom&from=2026-03-01&to=2026-03-31")
            assertThat(page.getByRole(AriaRole.HEADING, Page.GetByRoleOptions().setName("Reports"))).isVisible()
            page.waitForTimeout(500.0)

            val r = requests.last()
            assertEquals(Instant.parse("2026-03-01T05:00:00Z"), Instant.ofEpochSecond(r.from.seconds), "local midnight of the first day")
            assertEquals(
                Instant.parse("2026-04-01T04:00:00Z"),
                Instant.ofEpochSecond(r.to.seconds),
                "local midnight after the last day; the end is exclusive",
            )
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
        fun `20 a responder types 2 characters of a name and picks the commander from the suggestions`() {
            val email = unique("quinn").replace(' ', '-') + "@example.com"
            runBlocking { userRepository.save(User(Ids.new(), email, "Quinn Commander", createdAt = Instant.now())) }
            signIn()
            declareIncident(unique("Search is down"), "Checkout")
            val commander = card("Details").getByRole(AriaRole.COMBOBOX, Locator.GetByRoleOptions().setName("Commander"))
            val suggestions = card("Details").getByRole(AriaRole.LISTBOX, Locator.GetByRoleOptions().setName("Commander"))

            commander.fill("q")
            page.waitForTimeout(400.0)
            assertThat(suggestions).hasCount(0)

            commander.pressSequentially(email.substringBefore('@').drop(1))
            suggestions.getByRole(AriaRole.OPTION, Locator.GetByRoleOptions().setName("Quinn Commander · $email")).click()

            assertThat(suggestions).hasCount(0)
            assertThat(commander).hasValue("Quinn Commander · $email")
        }

        private fun createTeam(name: String) {
            page.navigate("/settings/directory")
            page.getByPlaceholder("New team name").fill(name)
            card("Teams").getByRole(AriaRole.BUTTON, Locator.GetByRoleOptions().setName("Add")).click()
            assertThat(card("Teams").getByText(name, Locator.GetByTextOptions().setExact(true))).isVisible()
        }

        private fun openOnCall(team: String) {
            page.navigate("/oncall")
            page.getByRole(AriaRole.COMBOBOX, Page.GetByRoleOptions().setName("Team")).selectOption(SelectOption().setLabel(team))
            assertThat(card("Members")).isVisible()
        }

        private fun declareIncident(
            title: String,
            team: String,
        ) {
            page.navigate("/incidents")
            button("Declare incident").click()
            page.getByPlaceholder("Checkout returns errors").fill(title)
            button("Teams").click()
            page.getByRole(AriaRole.MENUITEMCHECKBOX, Page.GetByRoleOptions().setName(team)).click()
            page.keyboard().press("Escape")
            button("Declare", exact = true).click()
            assertThat(page.getByRole(AriaRole.HEADING, Page.GetByRoleOptions().setName(title))).isVisible()
        }

        private fun detailRow(
            details: Locator,
            label: String,
        ): Locator =
            details
                .locator(
                    "div.flex",
                ).filter(
                    Locator.FilterOptions().setHas(
                        page.locator("span.eyebrow").getByText(label, Locator.GetByTextOptions().setExact(true)),
                    ),
                )

        private fun nowCard(eyebrow: String): Locator =
            page.locator("section div.rounded-2xl").filter(Locator.FilterOptions().setHasText(eyebrow))
    }
