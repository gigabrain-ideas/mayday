package mayday.shared.infrastructure.slack

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import mayday.shared.infrastructure.chat.ChatException
import mayday.shared.infrastructure.chat.sendWithinLimit
import mayday.shared.infrastructure.json.JSON
import mayday.shared.infrastructure.json.flag
import mayday.shared.infrastructure.json.text
import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.time.Duration

/** Slack refused a call or did not answer it. [code] is the error code of the Slack Web API, for example `users_not_found`. */
class SlackException(
    method: String,
    code: String,
    cause: Throwable? = null,
) : ChatException("Slack", method, code, cause)

/** The Slack Web API with the bot token of one workspace. [apiUrl] ends with a slash. */
class SlackClient(
    private val apiUrl: String,
    private val token: String,
    private val http: HttpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build(),
) {
    /** Slack answers HTTP 200 also for errors: the field `ok` decides. */
    suspend fun call(
        method: String,
        vararg args: Pair<String, String>,
    ): JsonObject {
        val form = args.joinToString("&") { (k, v) -> "$k=${URLEncoder.encode(v, Charsets.UTF_8)}" }
        val answer =
            send(method, apiUrl + method, form, "application/x-www-form-urlencoded; charset=utf-8") {
                header("Authorization", "Bearer $token")
            }
        val body =
            try {
                JSON.parseToJsonElement(answer).jsonObject
            } catch (e: IllegalArgumentException) {
                throw SlackException(method, "invalid_answer", e)
            }
        if (!body.flag("ok")) throw SlackException(method, body.text("error") ?: "unknown")
        return body
    }

    /** Answers a command at the [responseUrl] that came with it. Only the person who typed the command sees [text]. */
    suspend fun respond(
        responseUrl: String,
        text: String,
    ) {
        val body = JsonObject(mapOf("response_type" to JsonPrimitive("ephemeral"), "text" to JsonPrimitive(text)))
        send("response_url", responseUrl, body.toString(), "application/json; charset=utf-8")
    }

    private suspend fun send(
        method: String,
        url: String,
        body: String,
        contentType: String,
        more: HttpRequest.Builder.() -> Unit = {},
    ): String {
        val request =
            HttpRequest
                .newBuilder(URI(url))
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", contentType)
                .apply(more)
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build()
        val answer =
            try {
                http.sendWithinLimit(request)
            } catch (e: IOException) {
                throw SlackException(method, "unreachable", e)
            }
        return when (answer.statusCode()) {
            200 -> answer.body()
            429 -> throw SlackException(method, "ratelimited")
            else -> throw SlackException(method, "http_${answer.statusCode()}")
        }
    }
}
