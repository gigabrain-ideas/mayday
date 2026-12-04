package mayday.audit.infrastructure

import com.sun.net.httpserver.HttpServer
import mayday.audit.domain.secondary.AuditSinkContract
import org.junit.jupiter.api.AfterEach
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList

/** A local HTTP server that plays the destination and records the requests. */
abstract class HttpDestinationContract : AuditSinkContract() {
    protected class Request(
        val path: String,
        val query: String?,
        val headers: Map<String, String>,
        val body: String,
    )

    protected val requests = CopyOnWriteArrayList<Request>()

    @Volatile protected var status = 204
    private val server: HttpServer =
        HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/") { ex ->
                val body = ex.requestBody.readAllBytes().toString(Charsets.UTF_8)
                requests +=
                    Request(
                        ex.requestURI.path,
                        ex.requestURI.query,
                        ex.requestHeaders.mapValues { it.value.first() }.mapKeys { it.key.lowercase() },
                        body,
                    )
                ex.sendResponseHeaders(status, -1)
                ex.close()
            }
            start()
        }
    protected val base get() = "http://127.0.0.1:${server.address.port}"

    @AfterEach
    fun stop() = server.stop(0)
}
