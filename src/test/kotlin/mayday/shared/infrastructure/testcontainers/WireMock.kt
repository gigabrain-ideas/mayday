package mayday.shared.infrastructure.testcontainers

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import mayday.shared.infrastructure.json.JSON
import mayday.shared.infrastructure.json.text
import org.testcontainers.containers.GenericContainer
import org.testcontainers.containers.wait.strategy.Wait
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse

/** One WireMock container that plays the servers of the chat products. */
object WireMock {
    const val IMAGE = "wiremock/wiremock:3.13.2"

    private val http = HttpClient.newHttpClient()
    private val container: GenericContainer<*> by lazy {
        GenericContainer(IMAGE)
            .withExposedPorts(8080)
            .waitingFor(Wait.forHttp("/__admin/health"))
            .also { it.start() }
    }

    val url: String get() = "http://${container.host}:${container.getMappedPort(8080)}"

    fun reset() {
        admin("POST", "reset")
    }

    fun stub(mapping: String) {
        admin("POST", "mappings", mapping)
    }

    /** Each request to an address that starts with [path], the oldest first. */
    fun requests(path: String): List<JsonObject> =
        JSON
            .parseToJsonElement(admin("GET", "requests"))
            .jsonObject["requests"]!!
            .jsonArray
            .map { it.jsonObject["request"]!!.jsonObject }
            .filter { it.text("url")!!.startsWith(path) }
            .reversed()

    private fun admin(
        method: String,
        path: String,
        body: String = "",
    ): String {
        val request =
            HttpRequest
                .newBuilder(URI("$url/__admin/$path"))
                .method(method, HttpRequest.BodyPublishers.ofString(body))
                .build()
        val r = http.send(request, HttpResponse.BodyHandlers.ofString())
        check(r.statusCode() in 200..299) { "WireMock $method $path: HTTP ${r.statusCode()} ${r.body()}" }
        return r.body()
    }
}
