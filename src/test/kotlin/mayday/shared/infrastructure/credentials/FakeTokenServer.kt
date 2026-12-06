package mayday.shared.infrastructure.credentials

import com.sun.net.httpserver.HttpServer
import mayday.Gate
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * In-process OAuth 2.0 authorization server. Each token call issues `t<n>` unless [respond] says otherwise.
 * GET requests answer with [metadata] (issuer metadata documents); null means 404.
 */
class FakeTokenServer : AutoCloseable {
    val calls = AtomicInteger()
    val forms = ConcurrentLinkedQueue<Map<String, String>>()
    val paths = ConcurrentLinkedQueue<String>()
    val authorizations = ConcurrentLinkedQueue<String>()
    val metadataPaths = ConcurrentLinkedQueue<String>()

    @Volatile var metadata: (String) -> String? = { null }

    /** While set, a token call waits until the test opens the gate. */
    @Volatile var gate: Gate? = null

    @Volatile var respond: (Int) -> Pair<Int, String> = { n -> 200 to """{"access_token":"t$n","token_type":"Bearer","expires_in":3600}""" }

    private val executor = Executors.newVirtualThreadPerTaskExecutor()
    private val server =
        HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            executor = this@FakeTokenServer.executor
            createContext("/") { ex ->
                ex.use {
                    if (ex.requestMethod == "GET") {
                        metadataPaths += ex.requestURI.path
                        val doc = metadata(ex.requestURI.path)?.toByteArray()
                        ex.responseHeaders["Content-Type"] = listOf("application/json")
                        ex.sendResponseHeaders(if (doc == null) 404 else 200, doc?.size?.toLong() ?: -1)
                        doc?.let { ex.responseBody.write(it) }
                        return@use
                    }
                    val n = calls.incrementAndGet()
                    authorizations += ex.requestHeaders.getFirst("Authorization").orEmpty()
                    paths += ex.requestURI.path
                    forms +=
                        String(ex.requestBody.readAllBytes()).split('&').filter { it.isNotEmpty() }.associate {
                            val (k, v) = it.split('=', limit = 2)
                            URLDecoder.decode(k, Charsets.UTF_8) to URLDecoder.decode(v, Charsets.UTF_8)
                        }
                    gate?.pass()
                    val (status, body) = respond(n)
                    val bytes = body.toByteArray()
                    ex.responseHeaders["Content-Type"] = listOf("application/json")
                    ex.sendResponseHeaders(status, bytes.size.toLong())
                    ex.responseBody.write(bytes)
                }
            }
            start()
        }

    val base get() = "http://127.0.0.1:${server.address.port}"
    val url get() = "$base/oauth2/token"

    override fun close() {
        server.stop(0)
        executor.close()
    }
}
