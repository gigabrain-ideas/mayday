package mayday.shared.infrastructure.slack

import kotlinx.coroutines.delay
import kotlinx.coroutines.future.await
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import mayday.shared.infrastructure.json.JSON
import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

/** Slack refused a call or did not answer it. [code] is the error code of the Slack Web API, for example `users_not_found`. */
class SlackException(
    val method: String,
    val code: String,
    cause: Throwable? = null,
) : RuntimeException("Slack $method failed: $code", cause)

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

    /** Waits and tries again when Slack limits the rate, but only for a moment: the pages of other alerts wait too. */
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
        var tries = 1
        while (true) {
            val r =
                try {
                    http.sendAsync(request, HttpResponse.BodyHandlers.ofString()).await()
                } catch (e: IOException) {
                    throw SlackException(method, "unreachable", e)
                }
            if (r.statusCode() == 200) return r.body()
            if (r.statusCode() != 429) throw SlackException(method, "http_${r.statusCode()}")
            val seconds = r.headers().firstValueAsLong("Retry-After").orElse(1)
            if (tries++ == RATE_LIMIT_TRIES || seconds > LONGEST_WAIT_SECONDS) throw SlackException(method, "ratelimited")
            delay(seconds * 1000)
        }
    }

    private companion object {
        const val RATE_LIMIT_TRIES = 3
        const val LONGEST_WAIT_SECONDS = 2L
    }
}
