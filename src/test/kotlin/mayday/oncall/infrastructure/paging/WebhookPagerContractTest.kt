package mayday.oncall.infrastructure.paging

import com.sun.net.httpserver.HttpServer
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mayday.oncall.domain.model.PageNotice
import mayday.oncall.domain.model.PageRecipient
import mayday.shared.domain.model.Ids
import mayday.shared.domain.model.Severity
import mayday.shared.domain.services.Crypto
import mayday.shared.infrastructure.json.JSON
import mayday.suspendTest
import java.net.InetSocketAddress
import java.util.concurrent.CompletableFuture
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails

private const val MAYDAY = "https://mayday.example.com"

/** Contract for a paging endpoint: what a chat bridge or SMS gateway gets, and when Mayday counts a page as delivered. */
class WebhookPagerContractTest {
    private val notice =
        PageNotice(
            Ids.new(),
            "Disk 95% on db-1",
            Severity.SEV2,
            Ids.new(),
            Ids.new(),
            "Default",
            1,
            1,
            false,
            listOf(PageRecipient(Ids.new(), "Ana", "ana@example.com")),
        )

    private class Received(
        val body: String,
        val timestamp: String,
        val signature: String?,
        val extra: String?,
    )

    private fun endpoint(
        status: Int,
        received: CompletableFuture<Received> = CompletableFuture(),
    ) = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/page") { ex ->
            val h = ex.requestHeaders
            received.complete(
                Received(
                    ex.requestBody.readAllBytes().toString(Charsets.UTF_8),
                    h.getFirst("X-Mayday-Timestamp"),
                    h.getFirst("X-Mayday-Signature"),
                    h.getFirst("X-Extra"),
                ),
            )
            ex.sendResponseHeaders(status, -1)
            ex.close()
        }
        start()
    }

    private fun HttpServer.url() = "http://127.0.0.1:${address.port}/page"

    @Test
    fun `a paging gateway receives the page signed with the shared secret and its own headers`() =
        suspendTest {
            val received = CompletableFuture<Received>()
            val server = endpoint(202, received)
            try {
                WebhookPager(server.url(), MAYDAY, "s3cret", mapOf("X-Extra" to "on")).page(notice)
                val r = received.get()
                assertEquals("sha256=" + Crypto.hmacHex("s3cret", "${r.timestamp}.${r.body}"), r.signature)
                assertEquals("on", r.extra)
                val json = JSON.parseToJsonElement(r.body).jsonObject
                assertEquals(notice.alertTitle, json["alertTitle"]!!.jsonPrimitive.content)
                assertEquals("https://mayday.example.com/alerts/${notice.alertId}", json["alertUrl"]!!.jsonPrimitive.content)
                assertEquals(notice.alertId.toString(), json["alertId"]!!.jsonPrimitive.content)
            } finally {
                server.stop(0)
            }
        }

    @Test
    fun `a paging gateway with no secret receives no signature`() =
        suspendTest {
            val received = CompletableFuture<Received>()
            val server = endpoint(200, received)
            try {
                WebhookPager(server.url(), MAYDAY).page(notice)
                assertEquals(null, received.get().signature)
            } finally {
                server.stop(0)
            }
        }

    @Test
    fun `a page that the paging gateway refuses is not delivered`() =
        suspendTest {
            for (status in listOf(302, 400, 500)) {
                val server = endpoint(status)
                try {
                    assertFails("HTTP $status") { WebhookPager(server.url(), MAYDAY).page(notice) }
                } finally {
                    server.stop(0)
                }
            }
        }
}
