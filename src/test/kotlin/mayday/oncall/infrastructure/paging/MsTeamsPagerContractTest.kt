package mayday.oncall.infrastructure.paging

import mayday.oncall.domain.model.PageNotice
import mayday.oncall.domain.model.PageRecipient
import mayday.shared.domain.model.Ids
import mayday.shared.domain.model.Severity
import mayday.shared.infrastructure.json.text
import mayday.shared.infrastructure.msteams.MicrosoftTokens
import mayday.shared.infrastructure.msteams.MsTeamsClient
import mayday.shared.infrastructure.msteams.MsTeamsException
import mayday.shared.infrastructure.testcontainers.MsTeams
import mayday.shared.infrastructure.testcontainers.WireMock
import mayday.shared.infrastructure.testcontainers.card
import mayday.shared.infrastructure.testcontainers.cardButtons
import mayday.shared.infrastructure.testcontainers.cardLines
import mayday.shared.infrastructure.testcontainers.objects
import mayday.suspendTest
import java.net.ServerSocket
import java.util.UUID
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** What a person on call gets in Microsoft Teams, and when Mayday counts the page as delivered. */
class MsTeamsPagerContractTest {
    private val ana = PageRecipient(Ids.new(), "Ana", "ana@example.com")
    private val ben = PageRecipient(Ids.new(), "Ben", "ben@example.com")
    private val eve = PageRecipient(Ids.new(), "Eve", "eve@example.com")
    private val anaInEntra = UUID.randomUUID()
    private val benInEntra = UUID.randomUUID()

    @BeforeTest
    fun organization() {
        MsTeams.reset()
        MsTeams.member(anaInEntra, ana.email)
        MsTeams.member(benInEntra, ben.email)
    }

    private fun pager(clientSecret: String = MsTeams.CLIENT_SECRET): MsTeamsPager {
        val teams = MsTeams.properties(clientSecret)
        return MsTeamsPager(MsTeamsClient(teams, MicrosoftTokens(teams)), "https://mayday.example.com")
    }

    private fun notice(
        vararg people: PageRecipient,
        title: String = "Disk full",
    ) = PageNotice(Ids.new(), title, Severity.SEV2, Ids.new(), Ids.new(), "Checkout", 1, 1, false, people.toList())

    private suspend fun refused(
        page: PageNotice,
        pager: MsTeamsPager = pager(),
    ) = assertFailsWith<MsTeamsException> { pager.page(page) }.code

    @Test
    fun `each person on call gets a message with the alert, its link and the buttons`() =
        suspendTest {
            val page = notice(ana, ben)
            pager().page(page)
            for (person in listOf(anaInEntra, benInEntra)) {
                val message = MsTeams.messages(person).single().second
                assertEquals("SEV2 Disk full", message.text("summary"), "the text of the notification on the phone")
                assertEquals(listOf("SEV2 Disk full", "Level 1 of Checkout"), message.cardLines())
                assertEquals(
                    listOf("acknowledge ${page.alertId}", "resolve ${page.alertId}", "https://mayday.example.com/alerts/${page.alertId}"),
                    message.cardButtons(),
                )
            }
        }

    @Test
    fun `an alert title cannot hide a link, because the card shows it as plain text runs`() =
        suspendTest {
            pager().page(notice(ana, title = "[Sign in](http://evil.example)"))
            val message = MsTeams.messages(anaInEntra).single().second
            assertEquals("SEV2 [Sign in](http://evil.example)", message.cardLines().first())
            assertEquals(
                setOf("RichTextBlock"),
                message
                    .card()
                    .objects("body")
                    .map { it.text("type") }
                    .toSet(),
            )
        }

    @Test
    fun `a very long alert title is cut in the message`() =
        suspendTest {
            pager().page(notice(ana, title = "x".repeat(200) + "END"))
            assertEquals(
                "SEV2 " + "x".repeat(200),
                MsTeams
                    .messages(anaInEntra)
                    .single()
                    .second
                    .cardLines()
                    .first(),
            )
        }

    @Test
    fun `one person is not in the organization, the other one still gets the page, and the page counts as failed`() =
        suspendTest {
            assertEquals("user_not_found", refused(notice(eve, ana)))
            assertEquals(1, MsTeams.messages(anaInEntra).size)
        }

    @Test
    fun `guests and disabled accounts get no page`() =
        suspendTest {
            MsTeams.member(UUID.randomUUID(), eve.email, type = "Guest")
            assertEquals("user_not_found", refused(notice(eve)))
            MsTeams.member(UUID.randomUUID(), eve.email, enabled = false)
            assertEquals("user_not_found", refused(notice(eve)))
        }

    @Test
    fun `a person with no mailbox gets the page by the sign-in name`() =
        suspendTest {
            val id = UUID.randomUUID()
            MsTeams.member(id, email = null, principalName = "Eve@Example.com", searchedAs = eve.email)
            pager().page(notice(eve))
            assertEquals(1, MsTeams.messages(id).size)
        }

    @Test
    fun `the sign-in name of one person is the email of another, and the page does not go to the wrong person`() =
        suspendTest {
            MsTeams.member(UUID.randomUUID(), email = "other@example.com", principalName = eve.email, searchedAs = eve.email)
            assertEquals("user_not_found", refused(notice(eve)))
        }

    @Test
    fun `a person with an apostrophe in the email gets the page`() =
        suspendTest {
            val id = UUID.randomUUID()
            MsTeams.member(id, "o'neil@example.com")
            pager().page(notice(PageRecipient(Ids.new(), "O'Neil", "o'neil@example.com")))
            assertEquals(1, MsTeams.messages(id).size)
        }

    @Test
    fun `a person who does not have the app gets no page, and the page counts as failed`() =
        suspendTest {
            MsTeams.member(UUID.randomUUID(), eve.email, installed = false)
            assertEquals("ForbiddenOperationException", refused(notice(eve)))
        }

    @Test
    fun `the same person paged again and again is looked up one time, with one sign-in for each Microsoft API`() =
        suspendTest {
            val pager = pager()
            repeat(3) { pager.page(notice(ana)) }
            assertEquals(3, MsTeams.messages(anaInEntra).size)
            assertEquals(1, WireMock.requests("/graph/users").size)
            assertEquals(2, WireMock.requests("/login/").size)
        }

    @Test
    fun `the client secret expired, and the page counts as failed`() =
        suspendTest { assertEquals("invalid_client", refused(notice(ana), pager(clientSecret = "expired"))) }

    @Test
    fun `Teams limits the rate, and the page arrives after the wait that Teams asks for`() =
        suspendTest {
            limited("1")
            pager().page(notice(ana))
            assertEquals(2, MsTeams.messages(anaInEntra).size, "one refused try and one that arrived")
        }

    @Test
    fun `Teams names a date as the end of the limit, and the page fails at once`() =
        suspendTest {
            limited("Thu, 31 Dec 2026 23:59:59 GMT")
            assertEquals("http_429", refused(notice(ana)))
            assertEquals(1, MsTeams.messages(anaInEntra).size)
        }

    @Test
    fun `nobody can reach Microsoft, and the page counts as failed`() =
        suspendTest {
            val closed = ServerSocket(0).use { it.localPort }
            val teams = MsTeams.properties().copy(graphUrl = "http://127.0.0.1:$closed")
            assertEquals("unreachable", refused(notice(ana), MsTeamsPager(MsTeamsClient(teams, MicrosoftTokens(teams)), "")))
        }

    @Test
    fun `a proxy answers with a web page in place of Microsoft, and the page counts as failed`() =
        suspendTest {
            MsTeams.stub("GET", "/graph/users", "<html>Sign in</html>", priority = 2)
            assertEquals("invalid_answer", refused(notice(ana)))
        }

    private fun limited(retryAfter: String) =
        MsTeams.stub(
            "POST",
            "/teams/v3/conversations/.+",
            "",
            status = 429,
            headers = mapOf("Retry-After" to retryAfter),
            priority = 2,
            once = true,
        )
}
