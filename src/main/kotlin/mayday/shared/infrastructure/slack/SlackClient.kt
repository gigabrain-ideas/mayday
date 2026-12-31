package mayday.shared.infrastructure.slack

import kotlinx.coroutines.delay
import kotlinx.coroutines.future.await
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import mayday.shared.infrastructure.json.JSON
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

/** Slack refused a call. [code] is the error code of the Slack Web API, for example `users_not_found`. */
class SlackException(
    val method: String,
    val code: String,
) : RuntimeException("Slack $method failed: $code")

/** The Slack Web API with the bot token of one workspace. [apiUrl] ends with a slash. */
class SlackClient(
    private val apiUrl: String,
    private val token: String,
    private val http: HttpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build(),
) {
    /** Slack answers HTTP 200 also for errors: the field `ok` decides. Waits and tries again when Slack limits the rate. */
    suspend fun call(
        method: String,
        vararg args: Pair<String, String>,
    ): JsonObject {
        val request =
            HttpRequest
                .newBuilder(URI(apiUrl + method))
                .timeout(Duration.ofSeconds(10))
                .header("Authorization", "Bearer $token")
                .header("Content-Type", "application/x-www-form-urlencoded; charset=utf-8")
                .POST(
                    HttpRequest.BodyPublishers.ofString(args.joinToString("&") { (k, v) -> "$k=${URLEncoder.encode(v, Charsets.UTF_8)}" }),
                ).build()
        repeat(RATE_LIMIT_TRIES) {
            val r = http.sendAsync(request, HttpResponse.BodyHandlers.ofString()).await()
            if (r.statusCode() != 429) return answer(method, r)
            val seconds = r.headers().firstValueAsLong("Retry-After").orElse(1)
            if (seconds > LONGEST_WAIT_SECONDS) throw SlackException(method, "ratelimited")
            delay(seconds * 1000)
        }
        throw SlackException(method, "ratelimited")
    }

    private fun answer(
        method: String,
        r: HttpResponse<String>,
    ): JsonObject {
        if (r.statusCode() != 200) throw SlackException(method, "http_${r.statusCode()}")
        val body = JSON.parseToJsonElement(r.body()).jsonObject
        if (!body.flag("ok")) throw SlackException(method, body.text("error") ?: "unknown")
        return body
    }

    private companion object {
        const val RATE_LIMIT_TRIES = 3
        const val LONGEST_WAIT_SECONDS = 10L
    }
}
