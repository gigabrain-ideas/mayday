package mayday.oncall.infrastructure.paging

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import mayday.oncall.domain.model.PageNotice
import mayday.oncall.domain.model.PageRecipient
import mayday.shared.domain.model.Ids
import mayday.shared.domain.model.Severity
import mayday.shared.infrastructure.json.JSON
import mayday.shared.infrastructure.slack.SlackClient
import mayday.shared.infrastructure.slack.SlackException
import mayday.shared.infrastructure.slack.text
import mayday.shared.infrastructure.testcontainers.Slack
import mayday.suspendTest
import java.net.ServerSocket
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** What a person on call gets in Slack, and when Mayday counts the page as delivered. */
class SlackPagerContractTest {
    private val ana = PageRecipient(Ids.new(), "Ana", "ana@example.com")
    private val ben = PageRecipient(Ids.new(), "Ben", "ben@example.com")

    @BeforeTest
    fun workspace() {
        Slack.reset()
        Slack.member("U1ANA", ana.email)
        Slack.member("U2BEN", ben.email)
    }

    private fun pager(
        buttons: Boolean = true,
        token: String = Slack.TOKEN,
    ) = SlackPager(SlackClient(Slack.apiUrl, token), "https://mayday.example.com", buttons)

    private fun notice(
        vararg people: PageRecipient,
        title: String = "Disk full",
    ) = PageNotice(Ids.new(), title, Severity.SEV2, Ids.new(), Ids.new(), "Checkout", 1, 1, false, people.toList())

    private fun blocks(call: Map<String, String>) = JSON.parseToJsonElement(call.getValue("blocks")).jsonArray.map { it.jsonObject }

    private fun JsonElement.inner(vararg path: String): JsonObject = path.fold(jsonObject) { o, k -> o.getValue(k).jsonObject }

    @Test
    fun `each person on call gets a direct message with the alert, its link and the buttons`() =
        suspendTest {
            val page = notice(ana, ben)
            pager().page(page)

            val calls = Slack.calls("chat.postMessage")
            assertEquals(setOf("U1ANA", "U2BEN"), calls.map { it["channel"] }.toSet())
            assertEquals("SEV2 Disk full", calls.first()["text"], "the text of the notification on the phone")
            val (section, actions) = blocks(calls.first())
            assertEquals(
                "*SEV2* <https://mayday.example.com/alerts/${page.alertId}|Disk full>\nLevel 1 of Checkout",
                section.inner("text").text("text"),
            )
            assertEquals(
                listOf("acknowledge" to page.alertId.toString(), "resolve" to page.alertId.toString()),
                actions.getValue("elements").jsonArray.map { it.jsonObject.text("action_id") to it.jsonObject.text("value") },
            )
        }

    @Test
    fun `an installation with no signing secret sends pages without buttons`() =
        suspendTest {
            pager(buttons = false).page(notice(ana))
            assertEquals(listOf("section"), blocks(Slack.calls("chat.postMessage").single()).map { it.text("type") })
        }

    @Test
    fun `an alert title cannot call a whole channel or hide a link`() =
        suspendTest {
            pager().page(notice(ana, title = "<!channel> a|b & <http://evil.example|here>"))
            val call = Slack.calls("chat.postMessage").single()
            assertEquals("SEV2 &lt;!channel&gt; a|b &amp; &lt;http://evil.example|here&gt;", call["text"])
            val label =
                blocks(call)
                    .first()
                    .inner("text")
                    .text("text")!!
                    .substringAfter('|')
                    .substringBefore(">\n")
            assertEquals("&lt;!channel&gt; a¦b &amp; &lt;http://evil.example¦here&gt;", label)
        }

    @Test
    fun `one person has no Slack account, the other one still gets the page, and the page counts as failed`() =
        suspendTest {
            val stranger = PageRecipient(Ids.new(), "Eve", "eve@example.com")
            val e = assertFailsWith<SlackException> { pager().page(notice(stranger, ana)) }
            assertEquals("users_not_found", e.code)
            assertEquals(emptyList(), e.suppressed.toList())
            assertEquals(listOf("U1ANA"), Slack.calls("chat.postMessage").map { it["channel"] })
        }

    @Test
    fun `two people have no Slack account, and the error holds both failures`() =
        suspendTest {
            val strangers = arrayOf(PageRecipient(Ids.new(), "Eve", "eve@example.com"), PageRecipient(Ids.new(), "Dan", "dan@example.com"))
            assertEquals(1, assertFailsWith<SlackException> { pager().page(notice(*strangers)) }.suppressed.size)
        }

    @Test
    fun `a page that Slack refuses with HTTP 200 counts as failed`() =
        suspendTest {
            assertEquals("not_authed", assertFailsWith<SlackException> { pager(token = "xoxb-revoked").page(notice(ana)) }.code)
        }

    @Test
    fun `the same person paged again and again is looked up one time`() =
        suspendTest {
            val pager = pager()
            repeat(3) { pager.page(notice(ana)) }
            assertEquals(3, Slack.calls("chat.postMessage").size)
            assertEquals(1, Slack.calls("users.lookupByEmail").size)
        }

    @Test
    fun `Slack limits the rate, and the page arrives after the wait that Slack asks for`() =
        suspendTest {
            Slack.stub("chat.postMessage", "", status = 429, headers = mapOf("Retry-After" to "1"), once = true)
            pager().page(notice(ana))
            assertEquals(2, Slack.calls("chat.postMessage").size)
        }

    @Test
    fun `Slack limits the rate again and again, and the page fails after three tries`() =
        suspendTest {
            Slack.stub("chat.postMessage", "", status = 429, headers = mapOf("Retry-After" to "0"))
            assertEquals("ratelimited", assertFailsWith<SlackException> { pager().page(notice(ana)) }.code)
            assertEquals(3, Slack.calls("chat.postMessage").size)
        }

    @Test
    fun `nobody can reach Slack, and the page counts as failed`() =
        suspendTest {
            val closed = ServerSocket(0).use { it.localPort }
            val pager = SlackPager(SlackClient("http://127.0.0.1:$closed/api/", Slack.TOKEN), "https://mayday.example.com", true)
            assertEquals("unreachable", assertFailsWith<SlackException> { pager.page(notice(ana)) }.code)
        }

    @Test
    fun `a proxy answers with a web page in place of Slack, and the page counts as failed`() =
        suspendTest {
            Slack.stub("chat.postMessage", "<html>Sign in</html>")
            assertEquals("invalid_answer", assertFailsWith<SlackException> { pager().page(notice(ana)) }.code)
        }

    @Test
    fun `a very long alert title is cut in the message, because Slack refuses long sections`() =
        suspendTest {
            pager().page(notice(ana, title = "x".repeat(200) + "END"))
            val call = Slack.calls("chat.postMessage").single()
            assertEquals("SEV2 " + "x".repeat(200), call["text"])
            val section = blocks(call).first().inner("text").text("text")!!
            assertEquals("x".repeat(200), section.substringAfter('|').substringBefore('>'))
        }

    @Test
    fun `Slack asks for a wait of more than 2 seconds, and the page fails at once`() =
        suspendTest {
            Slack.stub("chat.postMessage", "", status = 429, headers = mapOf("Retry-After" to "3"), once = true)
            assertEquals("ratelimited", assertFailsWith<SlackException> { pager().page(notice(ana)) }.code)
            assertEquals(1, Slack.calls("chat.postMessage").size)
        }
}
