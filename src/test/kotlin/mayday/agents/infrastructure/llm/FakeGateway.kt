package mayday.agents.infrastructure.llm

import com.sun.net.httpserver.HttpServer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.jsonObject
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArrayList

/** An AI gateway in process. It records each request and answers with the queued replies. */
class FakeGateway : AutoCloseable {
    class Recorded(
        val path: String,
        val headers: Map<String, List<String>>,
        val body: String,
    ) {
        fun header(name: String): List<String> = headers[name.lowercase()].orEmpty()

        val json: JsonObject get() = Json.parseToJsonElement(body).jsonObject
    }

    class Reply(
        val status: Int,
        val body: String = "{}",
        val headers: Map<String, String> = emptyMap(),
    )

    val requests = CopyOnWriteArrayList<Recorded>()
    private val replies = ConcurrentLinkedQueue<Reply>()
    private val server =
        HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/") { ex ->
                val headers = ex.requestHeaders.entries.associate { (k, v) -> k.lowercase() to v.toList() }
                requests += Recorded(ex.requestURI.path, headers, ex.requestBody.readAllBytes().toString(Charsets.UTF_8))
                val reply = replies.poll() ?: Reply(500, """{"error":{"message":"no reply queued"}}""")
                reply.headers.forEach { (k, v) -> ex.responseHeaders.add(k, v) }
                ex.responseHeaders.add("Content-Type", "application/json")
                val bytes = reply.body.toByteArray()
                ex.sendResponseHeaders(reply.status, bytes.size.toLong())
                ex.responseBody.use { it.write(bytes) }
            }
            start()
        }
    val base = "http://127.0.0.1:${server.address.port}"

    fun reply(vararg r: Reply) = apply { replies.addAll(r) }

    override fun close() = server.stop(0)
}
