package mayday.e2e

import com.microsoft.playwright.Browser
import com.microsoft.playwright.BrowserContext
import com.microsoft.playwright.BrowserType
import com.microsoft.playwright.Locator
import com.microsoft.playwright.Page
import com.microsoft.playwright.Playwright
import com.microsoft.playwright.Route
import com.microsoft.playwright.Tracing
import com.microsoft.playwright.assertions.PlaywrightAssertions
import com.microsoft.playwright.options.AriaRole
import com.microsoft.playwright.options.SelectOption
import mayday.ServerContract
import mayday.shared.infrastructure.testcontainers.Gateway
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.TestInfo
import org.junit.jupiter.api.extension.AfterTestExecutionCallback
import org.junit.jupiter.api.extension.RegisterExtension
import java.nio.file.Files
import java.nio.file.Path

/**
 * Drives the real web interface in Chromium against the real server (see [ServerContract]) through Envoy and the front-end ([Gateway]).
 * Headless by default. MAYDAY_E2E_HEADED=true opens a visible browser; MAYDAY_E2E_SLOWMO sets the delay per action in ms (default 400 when headed).
 * A failed test keeps a Playwright trace in build/e2e (open it with `npx playwright show-trace` or https://trace.playwright.dev).
 */
@Tag("e2e")
abstract class BrowserContract : ServerContract() {
    companion object {
        private val headed = System.getenv("MAYDAY_E2E_HEADED").toBoolean()
        private val slowMo = System.getenv("MAYDAY_E2E_SLOWMO")?.toDoubleOrNull() ?: if (headed) 400.0 else 0.0
        private val artifacts = Path.of(System.getProperty("mayday.e2e.artifacts", "build/e2e"))

        private val dist: Path = Path.of(System.getProperty("mayday.e2e.web-dir", "web/dist"))
    }

    private lateinit var gateway: Gateway
    private lateinit var playwright: Playwright
    private lateinit var browser: Browser
    private lateinit var context: BrowserContext
    protected lateinit var page: Page
    protected val webUrl: String get() = gateway.url
    private var failed = false

    @RegisterExtension
    val failures = AfterTestExecutionCallback { failed = it.executionException.isPresent }

    @BeforeAll
    fun launch() {
        check(Files.exists(dist.resolve("index.html"))) { "No web interface in $dist. Run `make web` first." }
        gateway = Gateway(httpPort, grpcPort.port, dist)
        playwright = Playwright.create()
        browser = playwright.chromium().launch(BrowserType.LaunchOptions().setHeadless(!headed).setSlowMo(slowMo))
        PlaywrightAssertions.setDefaultAssertionTimeout(10_000.0)
    }

    @AfterAll
    fun shutdown() {
        browser.close()
        playwright.close()
        gateway.close()
    }

    @BeforeEach
    fun openPage() {
        failed = false
        open(null)
    }

    /** Opens a new page whose browser runs in [timeZone] (an IANA id). The page so far is closed. */
    protected fun useTimeZone(timeZone: String) {
        context.tracing().stop()
        context.close()
        open(timeZone)
    }

    /** Continues in a new tab. It shares the cookies of the browser, for example the session at the identity provider, and not the tokens of the first tab. */
    protected fun useNewTab() {
        page = context.newPage()
    }

    private fun open(timeZone: String?) {
        val options = Browser.NewContextOptions().setBaseURL(gateway.url).setViewportSize(1440, 900)
        context = browser.newContext(if (timeZone == null) options else options.setTimezoneId(timeZone))
        context.tracing().start(Tracing.StartOptions().setScreenshots(true).setSnapshots(true))
        page = context.newPage()
    }

    @AfterEach
    fun closePage(info: TestInfo) {
        val trace =
            if (failed) {
                artifacts.resolve(
                    "${javaClass.simpleName}-${info.displayName.replace(Regex("[^A-Za-z0-9]+"), "-")}.zip",
                )
            } else {
                null
            }
        context.tracing().stop(trace?.let { Tracing.StopOptions().setPath(it) })
        context.close()
    }

    protected fun assertThat(locator: Locator) = PlaywrightAssertions.assertThat(locator)

    protected fun assertThat(page: Page) = PlaywrightAssertions.assertThat(page)

    /**
     * Signs in like a person: the Sign in button leads to the Keycloak login page, which returns to the incidents.
     */
    protected fun signIn(username: String = "admin") {
        page.navigate("/")
        button("Sign in").click()
        fillLogin(username)
        assertThat(page.getByRole(AriaRole.HEADING, Page.GetByRoleOptions().setName("Incidents"))).isVisible()
    }

    /** From the next page load, the access token of a person expires after 5 seconds. The refresh token still renews it. */
    protected fun useShortAccessTokens() {
        page.route("**/config.json") { route ->
            val answer = route.fetch()
            route.fulfill(Route.FulfillOptions().setResponse(answer).setBody(answer.text().replace("mayday-web", "mayday-web-short")))
        }
    }

    /**
     * Fills in the Keycloak login page. The form is found by the field names that Keycloak reads and the id of its submit button, which stay
     * the same in each theme and language. The password of each test realm user is "<username>-password".
     */
    protected fun fillLogin(username: String) {
        page.locator("input[name=username]").fill(username)
        page.locator("input[name=password]").fill("$username-password")
        page.locator("#kc-login").click()
    }

    protected fun button(
        name: String,
        exact: Boolean = false,
    ): Locator = page.getByRole(AriaRole.BUTTON, Page.GetByRoleOptions().setName(name).setExact(exact))

    /** A card found by its header title. */
    protected fun card(title: String): Locator =
        page
            .locator(
                "div.rounded-2xl",
            ).filter(
                Locator.FilterOptions().setHas(page.locator("div.eyebrow").getByText(title, Locator.GetByTextOptions().setExact(true))),
            )

    protected fun unique(prefix: String) = "$prefix ${System.nanoTime().toString().takeLast(6)}"

    protected fun createTeam(name: String) {
        page.navigate("/settings/directory")
        page.getByPlaceholder("New team name").fill(name)
        card("Teams").getByRole(AriaRole.BUTTON, Locator.GetByRoleOptions().setName("Add")).click()
        assertThat(card("Teams").getByText(name, Locator.GetByTextOptions().setExact(true))).isVisible()
    }

    protected fun openOnCall(team: String) {
        page.navigate("/oncall")
        page.getByRole(AriaRole.COMBOBOX, Page.GetByRoleOptions().setName("Team")).selectOption(SelectOption().setLabel(team))
        assertThat(card("Members")).isVisible()
    }

    protected fun declareIncident(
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

    protected fun detailRow(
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

    protected fun nowCard(eyebrow: String): Locator =
        page.locator("section div.rounded-2xl").filter(Locator.FilterOptions().setHasText(eyebrow))
}
