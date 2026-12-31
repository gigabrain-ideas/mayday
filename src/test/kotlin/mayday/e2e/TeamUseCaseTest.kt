package mayday.e2e

import com.microsoft.playwright.Locator
import com.microsoft.playwright.Page
import com.microsoft.playwright.Route
import com.microsoft.playwright.options.AriaRole
import com.microsoft.playwright.options.SelectOption
import kotlinx.coroutines.runBlocking
import mayday.incidents.domain.model.NewIncident
import mayday.oncall.domain.model.EscalationLevel
import mayday.oncall.domain.model.EscalationPolicyInput
import mayday.oncall.domain.model.EscalationTarget
import mayday.oncall.domain.model.OverrideInput
import mayday.oncall.domain.model.ScheduleInput
import mayday.oncall.domain.model.ScheduleRotation
import mayday.oncall.domain.model.TargetKind
import mayday.organization.domain.model.TeamRole
import mayday.organization.domain.model.User
import mayday.organization.domain.services.asCaller
import mayday.policy.domain.model.Enforcement
import mayday.policy.domain.model.Keys
import mayday.policy.domain.model.Scope
import mayday.shared.domain.model.Forbidden
import mayday.shared.domain.model.Ids
import mayday.shared.domain.model.Severity
import org.springframework.test.context.TestPropertySource
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** Administrators set up projects, teams and people, and everyone sees who is on call. */
@TestPropertySource(properties = ["mayday.test.context=e2e-teams"])
class TeamUseCaseTest : BrowserContract() {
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
    fun `21 an administrator edits a shared schedule on the page of one team and the other team keeps it`() {
        val before = unique("Shared nights")
        val after = unique("Shared weekends")
        val admin = principal("admin")
        val schedule =
            runBlocking {
                asCaller(admin) {
                    onCallService.create(
                        ScheduleInput(
                            listOf(team.id, other.id),
                            before,
                            rotations = listOf(ScheduleRotation(startsAt = Instant.now(), participants = listOf(userOf("lead").id))),
                        ),
                    )
                }
            }
        signIn()
        openOnCall("Checkout")
        button(before, exact = true).click()
        card("Schedules").getByRole(AriaRole.BUTTON, Locator.GetByRoleOptions().setName("Edit")).click()
        page
            .getByRole(AriaRole.DIALOG)
            .locator("input")
            .first()
            .fill(after)
        button("Save schedule").click()

        assertThat(button(after, exact = true)).isVisible()
        assertEquals(listOf(team.id, other.id), runBlocking { asCaller(admin) { scheduleQueries.schedule(schedule.id) } }.teamIds)
    }

    @Test
    fun `22 an administrator selects another team in the policies and sees the values of that team`() {
        val key = Keys.POSTMORTEM_DUE_DAYS
        val admin = principal("admin")
        runBlocking { asCaller(admin) { policyService.set(Scope.TEAM, team.id, key, "3", Enforcement.NONE) } }
        signIn()
        page.navigate("/settings/policies")
        button("Team", exact = true).click()
        val teams = page.getByRole(AriaRole.COMBOBOX).filter(Locator.FilterOptions().setHasText("Select a team"))
        val dueDays = page.getByLabel("Postmortem due (days)")
        teams.selectOption(SelectOption().setLabel("Checkout"))
        assertThat(dueDays).hasValue("3")
        teams.selectOption(SelectOption().setLabel("SRE"))
        assertThat(dueDays).hasValue("7")

        teams.selectOption(SelectOption().setLabel("Checkout"))
        assertThat(dueDays).hasValue("3")
        button("Reset").click()
        assertThat(dueDays).hasValue("7")
    }

    @Test
    fun `23 a person whose sign-in fails at the identity provider can sign in again`() {
        page.navigate("/signin-callback?error=access_denied")
        assertThat(page.getByRole(AriaRole.ALERT)).containsText("The sign-in did not complete")
        signIn()
    }

    @Test
    fun `24 a person who returns after the access token expired stays signed in`() {
        signIn()
        page.evaluate(
            """() => {
              const key = Object.keys(sessionStorage).find((k) => k.startsWith("oidc.user:"));
              sessionStorage.setItem(key, JSON.stringify({ ...JSON.parse(sessionStorage.getItem(key)), expires_at: 1 }));
            }""",
        )
        // With no session at the identity provider, only the refresh token keeps the person signed in.
        page.context().clearCookies()
        page.reload()
        assertThat(page.getByRole(AriaRole.HEADING, Page.GetByRoleOptions().setName("Incidents"))).isVisible()
    }

    @Test
    fun `25 a member of one team of a shared schedule opens the page of the other team and covers in person`() {
        val name = unique("Shared cover")
        val admin = principal("admin")
        val schedule =
            runBlocking {
                asCaller(admin) {
                    onCallService.create(
                        ScheduleInput(
                            listOf(team.id, other.id),
                            name,
                            rotations = listOf(ScheduleRotation(startsAt = Instant.now(), participants = listOf(userOf("lead").id))),
                        ),
                    )
                }
            }
        signIn("member")
        val dialog = page.getByRole(AriaRole.DIALOG)
        for (openTeam in listOf("Checkout", "SRE")) {
            openOnCall(openTeam)
            button(name, exact = true).click()
            button("Add override").click()
            assertThat(dialog.getByRole(AriaRole.COMBOBOX)).hasValue(userOf("member").id.toString())
            assertThat(dialog.getByRole(AriaRole.OPTION)).hasCount(1)
        }
        dialog.getByRole(AriaRole.BUTTON, Locator.GetByRoleOptions().setName("Add override")).click()

        assertThat(card("Overrides").getByRole(AriaRole.BUTTON, Locator.GetByRoleOptions().setName("Remove override"))).isVisible()
        val now = Instant.now()
        val onCall = runBlocking { asCaller(admin) { onCallService.periods(schedule.id, now, now.plusSeconds(60)) } }
        assertEquals(userOf("member").id, onCall.first().userId)
    }

    @Test
    fun `26 a viewer reads the policies and sees no button to request a change`() {
        assertFailsWith<Forbidden> {
            runBlocking {
                asCaller(principal("viewer")) { policyService.requestChange(Scope.ORG, null, Keys.POSTMORTEM_DUE_DAYS, "3", "Audit") }
            }
        }
        signIn("viewer")
        page.navigate("/settings/policies")
        assertThat(page.getByLabel("Postmortem due (days)")).isVisible()
        assertThat(button("Request change")).hasCount(0)
    }

    @Test
    fun `28 a member asks the administrators to change a policy of the organization`() {
        val reason = unique("The audit needs it")
        signIn("member")
        page.navigate("/settings/policies")
        button("Request change").first().click()
        val dialog = page.getByRole(AriaRole.DIALOG)
        dialog.locator("textarea").fill(reason)
        dialog.getByRole(AriaRole.BUTTON, Locator.GetByRoleOptions().setName("Send request")).click()

        assertThat(page.getByText("Request sent to the administrators.")).isVisible()
        val requests = runBlocking { asCaller(principal("admin")) { policyService.changeRequests(null) } }
        assertEquals(userOf("member").id, requests.single { it.reason == reason }.requestedBy.id)
    }

    @Test
    fun `27 an administrator renames a schedule and its description stays`() {
        val before = unique("Described nights")
        val after = unique("Described weekends")
        val admin = principal("admin")
        val schedule =
            runBlocking {
                asCaller(admin) {
                    onCallService.create(
                        ScheduleInput(
                            listOf(team.id),
                            before,
                            rotations = listOf(ScheduleRotation(startsAt = Instant.now(), participants = listOf(userOf("lead").id))),
                            description = "Call the database vendor first",
                        ),
                    )
                }
            }
        signIn()
        openOnCall("Checkout")
        button(before, exact = true).click()
        card("Schedules").getByRole(AriaRole.BUTTON, Locator.GetByRoleOptions().setName("Edit")).click()
        page
            .getByRole(AriaRole.DIALOG)
            .locator("input")
            .first()
            .fill(after)
        button("Save schedule").click()

        assertThat(button(after, exact = true)).isVisible()
        assertEquals(
            "Call the database vendor first",
            runBlocking { asCaller(admin) { scheduleQueries.schedule(schedule.id) } }.description,
        )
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

    private fun scheduleWithOverride(): Pair<String, String> {
        val name = unique("Nights")
        val reason = unique("Lead is sick")
        runBlocking {
            asCaller(principal("admin")) {
                val lead = userOf("lead").id
                val rotation = ScheduleRotation(startsAt = Instant.now(), participants = listOf(lead))
                val schedule = onCallService.create(ScheduleInput(listOf(team.id), name, rotations = listOf(rotation)))
                val start = Instant.now().plus(1, ChronoUnit.HOURS)
                onCallService.createOverride(OverrideInput(schedule.id, lead, start, start.plus(1, ChronoUnit.DAYS), reason))
            }
        }
        return name to reason
    }

    @Test
    fun `30 a responder opens the on-call page on a slow computer and sees the overrides of the schedule`() {
        val (schedule, reason) = scheduleWithOverride()
        signIn()
        // Each read of the clock is 1 ms after the one before it, as on a slow computer.
        page.addInitScript("(() => { const now = Date.now.bind(Date); let reads = 0; Date.now = () => now() + reads++; })()")
        openOnCall("Checkout")
        button(schedule).click()

        assertThat(card("Overrides").getByText(reason)).isVisible()
    }

    @Test
    fun `31 a team owner edits an escalation policy while the schedules do not load and no schedule shows as deleted`() {
        val (schedule, _) = scheduleWithOverride()
        val policy = unique("Night paging")
        runBlocking {
            asCaller(principal("admin")) {
                val id = scheduleQueries.schedules(team.id).single { it.name == schedule }.id
                val level = EscalationLevel(5, listOf(EscalationTarget(TargetKind.SCHEDULE, id)))
                escalationService.create(EscalationPolicyInput(team.id, policy, levels = listOf(level)))
            }
        }
        signIn()
        page.route("**/mayday.v1.OnCallService/ListSchedules") { it.fulfill(Route.FulfillOptions().setStatus(503)) }
        openOnCall("Checkout")
        val row = card("Escalation policies").locator("div.px-4").filter(Locator.FilterOptions().setHasText(policy))
        assertThat(row).containsText("…")
        row.getByRole(AriaRole.BUTTON, Locator.GetByRoleOptions().setName("Edit")).click()

        assertThat(page.getByRole(AriaRole.DIALOG)).containsText("Level 1")
        assertThat(page.getByRole(AriaRole.DIALOG)).not().containsText("Deleted schedule")
    }

    @Test
    fun `32 an administrator picks another team and no policy or member of the previous team stays while it loads`() {
        val policy = unique("Checkout paging")
        runBlocking {
            asCaller(principal("admin")) {
                val level = EscalationLevel(5, listOf(EscalationTarget(TargetKind.USER, userOf("lead").id)))
                escalationService.create(EscalationPolicyInput(team.id, policy, levels = listOf(level)))
            }
        }
        signIn()
        openOnCall("Checkout")
        assertThat(card("Escalation policies").getByText(policy)).isVisible()
        assertThat(card("Members").getByText("lead@example.com")).isVisible()

        // The server does not answer these calls, so the page stays in the state "loading".
        for (load in listOf("EscalationService/ListPolicies", "DirectoryService/ListTeamMembers")) page.route("**/mayday.v1.$load") {}
        page.getByRole(AriaRole.COMBOBOX, Page.GetByRoleOptions().setName("Team")).selectOption(SelectOption().setLabel("SRE"))

        assertThat(card("Escalation policies").getByText(policy)).hasCount(0)
        assertThat(card("Members").getByText("lead@example.com")).hasCount(0)
    }

    @Test
    fun `33 a manager picks a longer report period, the report does not load, and the page says so`() {
        signIn()
        page.navigate("/reports")
        assertThat(page.getByText("Incidents per day by severity")).isVisible()

        page.route("**/mayday.v1.ReportService/GetReport") { it.fulfill(Route.FulfillOptions().setStatus(503)) }
        button("90 days").click()

        assertThat(page.getByText("Mayday could not load the report")).isVisible()
        assertThat(page.getByText("Incidents per day by severity")).hasCount(0)
    }

    @Test
    fun `34 a person with a session at the identity provider opens a link in a new tab and gets it with no sign-in page`() {
        signIn()
        useNewTab()
        page.addInitScript(
            """new MutationObserver(() => {
              if ([...document.querySelectorAll("button")].some((b) => b.textContent.trim() === "Sign in")) sessionStorage.setItem("saw-sign-in", "yes");
            }).observe(document, { childList: true, subtree: true });""",
        )

        page.navigate("/oncall")

        assertThat(page.getByRole(AriaRole.HEADING, Page.GetByRoleOptions().setName("On-call"))).isVisible()
        assertEquals(null, page.evaluate("sessionStorage.getItem('saw-sign-in')"))
    }

    @Test
    fun `35 a person with no session opens a link, sees the sign-in page with no error, and gets to the link after the sign-in`() {
        page.navigate("/oncall")

        assertThat(button("Sign in")).isVisible()
        assertThat(page.getByRole(AriaRole.ALERT)).hasCount(0)

        button("Sign in").click()
        fillLogin("admin")
        assertThat(page.getByRole(AriaRole.HEADING, Page.GetByRoleOptions().setName("On-call"))).isVisible()
    }

    @Test
    fun `36 a person signs out and a new tab does not sign them in again`() {
        signIn()

        button("Sign out").click()
        assertThat(button("Sign in")).isVisible()
        page.waitForURL("/")
        useNewTab()
        page.navigate("/")

        assertThat(button("Sign in")).isVisible()
    }

    @Test
    fun `37 the session of a person ends while they work and Mayday shows the sign-in page with no redirect`() {
        signIn()
        page.reload()
        assertThat(button("Sign out")).isVisible()
        val redirects = CopyOnWriteArrayList<String>()
        page.onRequest { if ("prompt=none" in it.url()) redirects += it.url() }
        // One step: a call in the background can also find the end of the session, before a separate click.
        page.evaluate(
            """() => {
              Object.keys(sessionStorage).filter((k) => k.startsWith("oidc.user:")).forEach((k) => sessionStorage.removeItem(k));
              document.querySelector('a[href="/oncall"]').click();
            }""",
        )

        assertThat(button("Sign in")).isVisible()
        assertEquals(emptyList(), redirects)
    }

    @Test
    fun `38 a person signs out, the identity provider keeps its session, and the tab does not sign them in again`() {
        page.route("**/.well-known/openid-configuration") { route ->
            val answer = route.fetch()
            val body = answer.text().replace("end_session_endpoint", "no_such_endpoint")
            route.fulfill(Route.FulfillOptions().setResponse(answer).setBody(body))
        }
        signIn()

        button("Sign out").click()
        assertThat(button("Sign in")).isVisible()
        page.reload()

        assertThat(button("Sign in")).isVisible()
    }

    @Test
    fun `39 a person with no session opens a link that names another host and sees the sign-in page of Mayday with no error`() {
        page.navigate("$webUrl//example.com/alerts")

        assertThat(button("Sign in")).isVisible()
        assertThat(page).hasURL("$webUrl/")
        assertThat(page.getByRole(AriaRole.ALERT)).hasCount(0)
    }
}
