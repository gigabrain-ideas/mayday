package mayday.shared.infrastructure.testcontainers

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import mayday.shared.infrastructure.json.JSON
import org.testcontainers.containers.GenericContainer
import org.testcontainers.containers.wait.strategy.Wait
import java.net.URI
import java.net.URLDecoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse

/**
 * The Slack Web API, played by WireMock in a container: Slack offers no server for tests. It answers as docs.slack.dev describes, with HTTP 200
 * and `ok: false` for errors, and it keeps each call. It proves what Mayday sends; only a real workspace proves that Slack shows it.
 */
object Slack {
    const val IMAGE = "wiremock/wiremock:3.13.2"
    const val TOKEN = "xoxb-test"
    const val SIGNING_SECRET = "slack-signing-secret"
    const val WORKSPACE = "T0MAYDAY"

    private val http = HttpClient.newHttpClient()
    private val container: GenericContainer<*> by lazy {
        GenericContainer(IMAGE)
            .withExposedPorts(8080)
            .waitingFor(Wait.forHttp("/__admin/health"))
            .also { it.start() }
    }

    val apiUrl: String get() = "http://${container.host}:${container.getMappedPort(8080)}/api/"

    /** The address that Slack sends with a command for the answer. It needs no token. */
    fun responseUrl(id: String) = apiUrl.removeSuffix("api/") + "responses/$id"

    /** The answers at [responseUrl], as Slack got them: JSON. */
    fun responses(id: String): List<String> = requests("/responses/$id").map { it.string("body") }

    /** No calls, no members, and the answers of a workspace that nobody joined. */
    fun reset() {
        admin("POST", "reset")
        stub("auth.test", """{"ok":true,"team_id":"$WORKSPACE","user_id":"U0BOT"}""")
        stub("users.lookupByEmail", """{"ok":false,"error":"users_not_found"}""")
        stub("users.info", """{"ok":false,"error":"user_not_found"}""")
        stub("chat.postMessage", """{"ok":true,"channel":"D1","ts":"1.1"}""")
        stub("chat.update", """{"ok":true,"channel":"D1","ts":"1.1"}""")
        admin(
            "POST",
            "mappings",
            """{"request":{"method":"POST","urlPathPattern":"/responses/.*","headers":{"Authorization":{"absent":true}}},"response":{"status":200,"body":"ok"}}""",
        )
        admin(
            "POST",
            "mappings",
            """{"priority":1,"request":{"urlPathPattern":"/api/.*","headers":{"Authorization":{"doesNotMatch":"Bearer $TOKEN"}}},
                "response":{"status":200,"body":"{\"ok\":false,\"error\":\"not_authed\"}"}}""",
        )
    }

    fun member(
        id: String,
        email: String,
        workspace: String = WORKSPACE,
        confirmed: Boolean = true,
        deleted: Boolean = false,
        delayMillis: Int = 0,
    ) {
        val user =
            """{"ok":true,"user":{"id":"$id","team_id":"$workspace","deleted":$deleted,"is_bot":false,"is_email_confirmed":$confirmed,"profile":{"email":"$email"}}}"""
        stub("users.info", user, "user" to id, delayMillis = delayMillis)
        stub("users.lookupByEmail", user, "email" to email)
    }

    /** The answer [body] to each call of [method], or only to calls with the field [on]. The newest answer wins. */
    fun stub(
        method: String,
        body: String,
        on: Pair<String, String>? = null,
        status: Int = 200,
        headers: Map<String, String> = emptyMap(),
        once: Boolean = false,
        delayMillis: Int = 0,
    ) {
        val mapping =
            buildJsonObject {
                put(
                    "priority",
                    if (once) {
                        2
                    } else if (on != null) {
                        3
                    } else {
                        5
                    },
                )
                putJsonObject("request") {
                    put("method", "POST")
                    put("urlPath", "/api/$method")
                    on?.let { (k, v) -> putJsonObject("formParameters") { putJsonObject(k) { put("equalTo", v) } } }
                }
                putJsonObject("response") {
                    put("status", status)
                    put("fixedDelayMilliseconds", delayMillis)
                    put("body", body)
                    putJsonObject("headers") { headers.forEach { (k, v) -> put(k, v) } }
                }
                if (once) {
                    put("scenarioName", "once $method")
                    put("requiredScenarioState", "Started")
                    put("newScenarioState", "done")
                }
            }
        admin("POST", "mappings", mapping.toString())
    }

    /** The fields of each call of [method], the oldest first. */
    fun calls(method: String): List<Map<String, String>> =
        requests("/api/$method").map { call ->
            call.string("body").split('&').associate { it.substringBefore('=') to decode(it.substringAfter('=', "")) }
        }

    private fun requests(path: String): List<JsonObject> =
        JSON
            .parseToJsonElement(admin("GET", "requests"))
            .jsonObject["requests"]!!
            .jsonArray
            .map { it.jsonObject["request"]!!.jsonObject }
            .filter { it.string("url") == path }
            .reversed()

    private fun JsonObject.string(key: String) = (this[key] as JsonPrimitive).content

    private fun decode(s: String) = URLDecoder.decode(s, Charsets.UTF_8)

    private fun admin(
        method: String,
        path: String,
        body: String = "",
    ): String {
        val request =
            HttpRequest
                .newBuilder(URI(apiUrl.removeSuffix("api/") + "__admin/$path"))
                .method(method, HttpRequest.BodyPublishers.ofString(body))
                .build()
        val r = http.send(request, HttpResponse.BodyHandlers.ofString())
        check(r.statusCode() in 200..299) { "WireMock $method $path: HTTP ${r.statusCode()} ${r.body()}" }
        return r.body()
    }
}
