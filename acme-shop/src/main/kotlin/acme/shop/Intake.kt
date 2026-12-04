package acme.shop

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.time.Instant

/** An alert as another monitoring tool sends it to `POST /api/v1/alerts` of Mayday. */
@Serializable
data class Signal(
    val title: String,
    val severity: String,
    val team: String,
    val source: String,
    val fingerprint: String,
    val status: String = "FIRING",
    val description: String = "",
    val labels: Map<String, String> = emptyMap(),
    val externalUrl: String? = null,
)

/** What Mayday answered. [alertId] and [incidentKey] are empty when the call failed. */
data class Delivery(
    val status: Int,
    val alertId: String = "",
    val incidentKey: String = "",
    val created: Boolean = false,
    val error: String = "",
)

fun interface AlertSink {
    fun send(signal: Signal): Delivery
}

/** The public alert intake of Mayday. [token] gives an access token with the scope mayday.alerts. */
class HttpIntake(
    private val base: String,
    private val token: () -> String,
    private val http: HttpClient = HttpClient.newHttpClient(),
) : AlertSink {
    private val json = Json { encodeDefaults = true }

    override fun send(signal: Signal): Delivery =
        try {
            val r =
                http.send(
                    HttpRequest
                        .newBuilder(URI.create(base.trimEnd('/') + "/api/v1/alerts"))
                        .timeout(Duration.ofSeconds(10))
                        .header("Authorization", "Bearer ${token()}")
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(json.encodeToString(Signal.serializer(), signal)))
                        .build(),
                    HttpResponse.BodyHandlers.ofString(),
                )
            if (r.statusCode() in 200..299) {
                val o = Json.parseToJsonElement(r.body()).jsonObject
                Delivery(
                    r.statusCode(),
                    o["alert"]
                        ?.jsonObject
                        ?.get("id")
                        ?.jsonPrimitive
                        ?.content
                        .orEmpty(),
                    o["incidentKey"]?.jsonPrimitive?.content.orEmpty(),
                    o["created"]?.jsonPrimitive?.content == "true",
                )
            } else {
                Delivery(r.statusCode(), error = r.body().take(300))
            }
        } catch (e: Exception) {
            Delivery(0, error = e.javaClass.simpleName + (e.message?.let { ": $it" } ?: ""))
        }
}

/** OAuth 2.0 client credentials grant. The token is kept until one minute before it expires. */
class ClientCredentials(
    private val tokenUrl: String,
    private val clientId: String,
    private val clientSecret: String,
    private val http: HttpClient = HttpClient.newHttpClient(),
) : () -> String {
    private var token = ""
    private var expires = Instant.MIN

    @Synchronized
    override fun invoke(): String {
        if (Instant.now().isBefore(expires)) return token
        val form = "grant_type=client_credentials&client_id=$clientId&client_secret=$clientSecret"
        val r =
            http.send(
                HttpRequest
                    .newBuilder(URI.create(tokenUrl))
                    .timeout(Duration.ofSeconds(10))
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(HttpRequest.BodyPublishers.ofString(form))
                    .build(),
                HttpResponse.BodyHandlers.ofString(),
            )
        check(r.statusCode() == 200) { "Token request failed with HTTP ${r.statusCode()}" }
        val o = Json.parseToJsonElement(r.body()).jsonObject
        token = o.getValue("access_token").jsonPrimitive.content
        expires = Instant.now().plusSeconds((o["expires_in"]?.jsonPrimitive?.content?.toLong() ?: 60) - 60)
        return token
    }
}
