package mayday.e2e

import com.microsoft.playwright.Locator
import com.microsoft.playwright.Page
import com.microsoft.playwright.Request
import com.microsoft.playwright.Route
import com.microsoft.playwright.assertions.LocatorAssertions
import com.microsoft.playwright.options.AriaRole
import kotlinx.coroutines.runBlocking
import mayday.alerting.domain.model.AlertSignal
import mayday.api.v1.ReportRequest
import mayday.incidents.domain.model.IncidentFilter
import mayday.incidents.domain.model.NewIncident
import mayday.organization.domain.model.User
import mayday.organization.domain.primary.asCaller
import mayday.shared.domain.model.DomainEvent
import mayday.shared.domain.model.Ids
import mayday.shared.domain.model.Severity
import mayday.shared.domain.secondary.EventBus
import mayday.shared.infrastructure.testcontainers.Keycloak
import org.springframework.test.context.TestPropertySource
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Responders declare, acknowledge and update incidents, and the pages stay correct when a load or a live reload fails. */
@TestPropertySource(properties = ["mayday.test.context=e2e-incidents", "mayday.live-ping-interval=300ms"])
class IncidentUseCaseTest : BrowserContract() {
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

    @Test
    fun `28 a responder edits a title, goes back in the history to another incident, and that incident keeps its title`() {
        val (first, second) = unique("Orders are slow") to unique("Search is down")
        val (id, other) =
            runBlocking {
                asCaller(principal("admin")) {
                    listOf(first, second).map {
                        incidentService.declare(NewIncident(it, severity = Severity.SEV3, teamIds = listOf(team.id))).id
                    }
                }
            }
        signIn()
        page.getByText(first).click()
        assertThat(page.getByRole(AriaRole.HEADING, Page.GetByRoleOptions().setName(first))).isVisible()
        page.getByRole(AriaRole.LINK, Page.GetByRoleOptions().setName("Incidents")).first().click()
        page.getByText(second).click()
        button("Edit title").click()
        val title = page.locator("form input").first()
        assertThat(title).hasValue(second)
        title.fill("$second again")

        // The history menu of the back button goes back two pages at one time.
        page.evaluate("() => history.go(-2)")
        assertThat(page.getByRole(AriaRole.HEADING, Page.GetByRoleOptions().setName(first))).isVisible()
        button("Edit title").click()
        assertThat(title).hasValue(first)
        page.waitForResponse("**/mayday.v1.IncidentService/UpdateIncident") { button("Save", exact = true).click() }

        val titles = runBlocking { asCaller(principal("admin")) { listOf(id, other).map { incidentQueries.get(it).title } } }
        assertEquals(listOf(first, second), titles)
    }

    @Test
    fun `40 a responder watches an incident longer than the access token lives and the live updates never stop`() {
        val incident = declare("Payments fail")
        val streams = openStreams()
        val opened = AtomicInteger()
        val loads = AtomicInteger()
        val gaps = AtomicInteger()
        page.onRequest {
            if (it.url().endsWith("/Subscribe")) opened.incrementAndGet()
            if (it.url().endsWith("/GetIncident")) loads.incrementAndGet()
        }
        page.onRequestFailed { if (it.url().endsWith("/Subscribe") && streams.isEmpty()) gaps.incrementAndGet() }
        page.onRequestFinished { if (it.url().endsWith("/Subscribe") && streams.isEmpty()) gaps.incrementAndGet() }
        useShortAccessTokens()
        signIn()
        page.navigate("/incidents/${incident.id}")
        assertThat(page.getByRole(AriaRole.HEADING, Page.GetByRoleOptions().setName(incident.title))).isVisible()
        // The page loads the incident when it opens, and again up to 5 seconds after its first stream connects.
        page.waitForCondition { loads.get() == 2 }
        opened.set(0)
        gaps.set(0)

        // Longer than the 5 seconds of a token, a ping and the longest delay of a reload.
        page.waitForTimeout(11_000.0)

        assertTrue(opened.get() >= 2, "the page opens a stream with each new token")
        assertEquals(0, gaps.get(), "moments with no live stream")
        assertEquals(2, loads.get(), "loads of the incident")
        page.waitForCondition { streams.size == 1 }
        runBlocking { asCaller(principal("admin")) { incidentService.addEntry(incident.id, "The payment provider is back.") } }
        assertThat(page.getByText("The payment provider is back.")).isVisible()
    }

    @Test
    fun `41 the identity provider ends the session of a person who only watches a page and Mayday shows the sign-in page`() {
        val person = unique("watcher").replace(' ', '-')
        Keycloak.createUser(person, emptyList())
        useShortAccessTokens()
        signIn(person)

        Keycloak.endSessions(person)

        assertThat(button("Sign in")).isVisible(reconnected)
    }

    @Test
    fun `42 a responder opens another page while the live stream is down and still sees how many alerts fire`() {
        val alert = AlertSignal(unique("Disk full"), Severity.SEV4, listOf("checkout"))
        runBlocking { asCaller(principal("admin")) { alertService.ingest(alert) } }
        val streams = openStreams()
        val counts = CopyOnWriteArrayList<Request>()
        page.onRequestFinished { if (it.url().endsWith("/CountAlerts")) counts += it }
        signIn("lead")
        val badge = page.locator("aside span[aria-label$=' firing']")
        assertThat(badge).isVisible()
        // The page loads the count when it opens, and again up to 5 seconds after its first stream connects.
        page.waitForCondition { counts.size == 2 && streams.size == 1 }

        // Mayday ends the streams of a disabled person. After that, the page waits at least 1 second before it opens a new stream.
        disable("lead", true)
        page.waitForCondition { streams.isEmpty() }
        assertThat(badge).hasCount(0)
        disable("lead", false)
        page.getByRole(AriaRole.LINK, Page.GetByRoleOptions().setName("On-call")).click()

        assertThat(badge).isVisible()
    }

    @Test
    fun `43 a responder opens two pages while the live stream is down and the tab holds only one stream after that`() {
        val streams = openStreams()
        signIn("lead")
        page.waitForCondition { streams.size == 1 }
        disable("lead", true)
        page.waitForCondition { streams.isEmpty() }
        disable("lead", false)

        // The stream of the first page fails, so the stream of the second page replaces two that wait for their next attempt.
        page.route("**/mayday.v1.EventService/Subscribe") { it.fulfill(Route.FulfillOptions().setStatus(503)) }
        page.waitForResponse("**/mayday.v1.EventService/Subscribe") {
            page.getByRole(AriaRole.LINK, Page.GetByRoleOptions().setName("On-call")).click()
        }
        page.unroute("**/mayday.v1.EventService/Subscribe")
        page.getByRole(AriaRole.LINK, Page.GetByRoleOptions().setName("Alerts")).click()
        page.waitForCondition { streams.size == 1 }

        // A stream waits at most 11 seconds before its next attempt.
        page.waitForTimeout(11_500.0)
        assertEquals(1, streams.size)
    }

    @Test
    fun `44 the identity provider is down when the access token expires and the responder still sees the updates after that`() {
        val incident = declare("Login fails")
        val streams = openStreams()
        val loads = AtomicInteger()
        page.onRequest { if (it.url().endsWith("/GetIncident")) loads.incrementAndGet() }
        useShortAccessTokens()
        signIn()
        page.navigate("/incidents/${incident.id}")
        assertThat(page.getByRole(AriaRole.HEADING, Page.GetByRoleOptions().setName(incident.title))).isVisible()
        // The page loads the incident when it opens, and again up to 5 seconds after its first stream connects.
        page.waitForCondition { loads.get() == 2 && streams.size == 1 }

        // The page cannot renew the token, so Mayday ends the stream. The update comes while the page has no stream.
        page.route("**/openid-connect/token") { it.abort() }
        page.waitForCondition { streams.isEmpty() }
        runBlocking { asCaller(principal("admin")) { incidentService.addEntry(incident.id, "The identity provider is back.") } }
        page.unroute("**/openid-connect/token")

        assertThat(page.getByText("The identity provider is back.")).isVisible(reconnected)
        assertThat(button("Sign in")).hasCount(0)
    }

    @Test
    fun `45 Mayday refuses one more live stream when a responder opens a page and the old stream keeps the updates coming`() {
        fire("Disk full")
        val streams = openStreams()
        val counts = CopyOnWriteArrayList<Request>()
        page.onRequestFinished { if (it.url().endsWith("/CountAlerts")) counts += it }
        signIn("lead")
        // The page loads the count when it opens, and again up to 5 seconds after its first stream connects.
        page.waitForCondition { counts.size == 2 && streams.size == 1 }
        val badge = page.locator("aside span[aria-label$=' firing']")
        val firing = badge.innerText().toInt()

        page.route("**/mayday.v1.EventService/Subscribe") { it.fulfill(Route.FulfillOptions().setStatus(503)) }
        page.waitForResponse("**/mayday.v1.EventService/Subscribe") {
            page.getByRole(AriaRole.LINK, Page.GetByRoleOptions().setName("On-call")).click()
        }
        fire("Disk broken")
        assertThat(badge).hasText("${firing + 1}")
        page.unroute("**/mayday.v1.EventService/Subscribe")
        page.getByRole(AriaRole.LINK, Page.GetByRoleOptions().setName("Alerts")).click()

        // Longer than the longest delay of a reload: the page does not load the count again.
        page.waitForTimeout(6_000.0)
        assertThat(badge).hasText("${firing + 1}")
        assertEquals(2, counts.size)
        assertEquals(1, streams.size)
    }

    @Test
    fun `46 a responder loses the live stream while Mayday refuses the stream of the next page and still sees how many alerts fire`() {
        fire("Disk full")
        val streams = openStreams()
        val counts = CopyOnWriteArrayList<Request>()
        page.onRequestFinished { if (it.url().endsWith("/CountAlerts")) counts += it }
        signIn("lead")
        val badge = page.locator("aside span[aria-label$=' firing']")
        page.waitForCondition { counts.size == 2 && streams.size == 1 }
        val first = streams.single()

        // Mayday accepts only the streams of the page that the test names: each page asks for other events.
        val accepted = AtomicReference(ByteArray(0))
        page.route("**/mayday.v1.EventService/Subscribe") {
            if (it.request().postDataBuffer().contentEquals(accepted.get())) {
                it.resume()
            } else {
                it
                    .fulfill(Route.FulfillOptions().setStatus(503))
            }
        }
        val (onCall, alerts) =
            listOf("On-call", "Alerts").map { name ->
                page
                    .waitForRequest("**/mayday.v1.EventService/Subscribe") {
                        page.getByRole(AriaRole.LINK, Page.GetByRoleOptions().setName(name)).click()
                    }.postDataBuffer()
            }
        accepted.set(onCall)
        page.waitForCondition { first !in streams && streams.size == 1 }

        // Mayday ends the stream of the first page, and accepts the stream of the second page after that.
        accepted.set(ByteArray(0))
        disable("lead", true)
        page.waitForCondition { streams.isEmpty() }
        assertThat(badge).hasCount(0)
        disable("lead", false)
        accepted.set(alerts)

        assertThat(badge).isVisible(reconnected)
    }

    @Test
    fun `47 a responder opens an incident while the first live stream connects and still sees an update that this stream does not carry`() {
        val incident = declare("Search is slow")
        val streams = openStreams()
        signIn()
        // No call of the first page is open when the test starts to hold calls.
        page.navigate("about:blank")
        page.clock().install()
        val firstLoad = AtomicReference<Route>()
        val firstStream = AtomicReference<Route>()
        val timelines = AtomicInteger()
        page.onRequestFinished { if (it.url().endsWith("/ListTimeline")) timelines.incrementAndGet() }
        page.route("**/mayday.v1.IncidentService/GetIncident") { if (!firstLoad.compareAndSet(null, it)) it.resume() }
        page.route("**/mayday.v1.EventService/Subscribe") {
            if (!firstStream.compareAndSet(null, it)) it.fulfill(Route.FulfillOptions().setStatus(503))
        }
        page.navigate("/incidents/${incident.id}")
        page.waitForCondition { firstLoad.get() != null && firstStream.get() != null }

        // The clock of the page stands still: the incident opens and the first stream connects before the page asks for more events.
        page.clock().pauseAt(System.currentTimeMillis() + 1_000)
        firstLoad.get().resume()
        assertThat(page.getByRole(AriaRole.HEADING, Page.GetByRoleOptions().setName(incident.title))).isVisible()
        firstStream.get().resume()
        page.waitForTimeout(1_000.0)
        page.clock().resume()

        // Mayday refuses the stream with the events of the incident until the page loaded the incident again.
        page.waitForCondition { timelines.get() == 2 }
        runBlocking { asCaller(principal("admin")) { incidentService.addEntry(incident.id, "The search index is back.") } }
        page.unroute("**/mayday.v1.EventService/Subscribe")

        assertThat(page.getByText("The search index is back.")).isVisible(reconnected)
        assertEquals(1, streams.size)
    }

    @Test
    fun `48 a responder leaves the incidents and comes back while the live streams connect slowly and still sees a new incident`() {
        val streams = openStreams()
        signIn()
        // No call of the first page is open when the test starts to hold calls.
        page.navigate("about:blank")
        val held = CopyOnWriteArrayList<Route>()
        val lists = AtomicInteger()
        page.onRequestFinished { if (it.url().endsWith("/ListIncidents")) lists.incrementAndGet() }
        page.route("**/mayday.v1.EventService/Subscribe") { held += it }
        page.navigate("/incidents")
        page.waitForCondition { lists.get() == 1 && held.isNotEmpty() }
        page.waitForTimeout(500.0)
        val (ofIncidents, ofOnCall, ofIncidentsAgain) =
            listOf(held.last()) +
                listOf("On-call", "Incidents").map { name ->
                    val before = held.size
                    page.getByRole(AriaRole.LINK, Page.GetByRoleOptions().setName(name)).click()
                    page.waitForCondition { held.size > before }
                    held.last()
                }
        page.waitForCondition { lists.get() == 2 }

        // The list loads again up to 11 seconds after the first stream connects. The stream of the other page then replaces that stream.
        ofIncidents.resume()
        page.waitForCondition({ lists.get() == 3 }, Page.WaitForConditionOptions().setTimeout(15_000.0))
        ofOnCall.resume()
        page.waitForCondition { ofIncidents.request() !in streams }
        val incident = declare("Images are missing")
        ofIncidentsAgain.resume()

        assertThat(page.getByText(incident.title)).isVisible(reconnected)
    }

    private fun fire(title: String) =
        runBlocking {
            asCaller(principal("admin")) { alertService.ingest(AlertSignal(unique(title), Severity.SEV4, listOf("checkout"))) }
        }

    private fun declare(title: String) =
        runBlocking {
            asCaller(principal("admin")) {
                incidentService.declare(NewIncident(unique(title), severity = Severity.SEV2, teamIds = listOf(team.id)))
            }
        }

    private fun disable(
        name: String,
        disabled: Boolean,
    ) = runBlocking { asCaller(principal("admin")) { identityService.updateUser(userOf(name).id, disabled = disabled) } }

    /** The live streams that the page has open now. The browser reports a stream that ended as a finished or a failed request. */
    private fun openStreams(): List<Request> {
        val streams = CopyOnWriteArrayList<Request>()
        page.onRequest { if (it.url().endsWith("/mayday.v1.EventService/Subscribe")) streams += it }
        page.onRequestFinished { streams -= it }
        page.onRequestFailed { streams -= it }
        return streams
    }

    /** Time for two streams to end (5 s each), the waits after them (at most 11 s and 21 s) and a reload (at most 5 s). */
    private val reconnected = LocatorAssertions.IsVisibleOptions().setTimeout(50_000.0)
}
