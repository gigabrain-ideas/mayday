package mayday.shared.infrastructure.testcontainers

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import mayday.shared.infrastructure.json.text
import java.net.URLDecoder

/**
 * The Slack Web API, played by WireMock in a container: Slack offers no server for tests. It answers as docs.slack.dev describes, with HTTP 200
 * and `ok: false` for errors, and it keeps each call. It proves what Mayday sends; only a real workspace proves that Slack shows it.
 */
object Slack {
    const val TOKEN = "xoxb-test"
    const val SIGNING_SECRET = "slack-signing-secret"
    const val WORKSPACE = "T0MAYDAY"

    val apiUrl: String get() = "${WireMock.url}/api/"

    /** The address that Slack sends with a command for the answer. It needs no token. */
    fun responseUrl(id: String) = "${WireMock.url}/responses/$id"

    /** The answers at [responseUrl], as Slack got them: JSON. */
    fun responses(id: String): List<String> = WireMock.requests("/responses/$id").map { it.text("body")!! }

    /** No calls, no members, and the answers of a workspace that nobody joined. */
    fun reset() {
        WireMock.reset()
        stub("auth.test", """{"ok":true,"team_id":"$WORKSPACE","user_id":"U0BOT"}""")
        stub("users.lookupByEmail", """{"ok":false,"error":"users_not_found"}""")
        stub("users.info", """{"ok":false,"error":"user_not_found"}""")
        stub("chat.postMessage", """{"ok":true,"channel":"D1","ts":"1.1"}""")
        stub("chat.update", """{"ok":true,"channel":"D1","ts":"1.1"}""")
        WireMock.stub(
            """{"request":{"method":"POST","urlPathPattern":"/responses/.*","headers":{"Authorization":{"absent":true}}},"response":{"status":200,"body":"ok"}}""",
        )
        WireMock.stub(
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
        WireMock.stub(mapping.toString())
    }

    /** The fields of each call of [method], the oldest first. */
    fun calls(method: String): List<Map<String, String>> =
        WireMock.requests("/api/$method").map { call ->
            call.text("body")!!.split('&').associate { it.substringBefore('=') to decode(it.substringAfter('=', "")) }
        }

    private fun decode(s: String) = URLDecoder.decode(s, Charsets.UTF_8)
}
