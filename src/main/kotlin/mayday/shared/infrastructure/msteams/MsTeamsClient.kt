package mayday.shared.infrastructure.msteams

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import mayday.shared.infrastructure.chat.ChatException
import mayday.shared.infrastructure.chat.sendWithinLimit
import mayday.shared.infrastructure.json.JSON
import mayday.shared.infrastructure.json.child
import mayday.shared.infrastructure.json.flag
import mayday.shared.infrastructure.json.text
import org.springframework.web.util.UriUtils
import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.time.Duration
import java.util.UUID

/** Microsoft refused a call or did not answer it. [code] is its error code, for example `ConversationNotFound`. */
class MsTeamsException(
    method: String,
    code: String,
    cause: Throwable? = null,
    val status: Int = 0,
) : ChatException("Microsoft Teams", method, code, cause)

/** An enabled account of the own Microsoft Entra tenant. */
data class MsTeamsMember(
    val id: UUID,
    val email: String,
)

/** A chat of the bot. [serviceUrl] is the address of the Teams region that serves it. */
data class MsTeamsChat(
    val serviceUrl: String,
    val id: String,
)

/** The REST APIs behind a Teams bot: the Bot Connector for messages and Microsoft Graph for people. */
class MsTeamsClient(
    private val teams: MsTeamsProperties,
    private val tokens: MicrosoftTokens,
    private val http: HttpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build(),
) {
    /** Null for a guest, a disabled account and an account of another organization: others decide which email these have. */
    suspend fun member(id: UUID): MsTeamsMember? =
        try {
            graph("users/$id?$FIELDS").member()
        } catch (e: MsTeamsException) {
            if (e.status == 404) null else throw e
        }

    suspend fun member(email: String): MsTeamsMember? {
        val value = "'" + email.replace("'", "''") + "'"
        val filter = URLEncoder.encode("mail eq $value or userPrincipalName eq $value", Charsets.UTF_8)
        val found = graph("users?\$filter=$filter&$FIELDS")["value"] as? JsonArray
        return found.orEmpty().firstNotNullOfOrNull { user ->
            user.jsonObject.member()?.takeIf { it.email.equals(email, ignoreCase = true) }
        }
    }

    /** The personal chat of the bot with a person. Teams gives the same chat each time. The person must have the app. */
    suspend fun chatWith(person: UUID): MsTeamsChat {
        val body =
            buildJsonObject {
                putJsonObject("bot") { put("id", "28:${teams.appId.trim()}") }
                putJsonArray("members") { addJsonObject { put("id", person.toString()) } }
                put("tenantId", teams.tenantId.trim())
                putJsonObject("channelData") { putJsonObject("tenant") { put("id", teams.tenantId.trim()) } }
            }
        val chat = connector("POST", teams.serviceUrl, "", body)
        return MsTeamsChat(teams.serviceUrl, chat.text("id") ?: throw MsTeamsException("conversations", "invalid_answer"))
    }

    suspend fun send(
        chat: MsTeamsChat,
        message: JsonObject,
    ) {
        connector("POST", chat.serviceUrl, "/${chat.id.segment()}/activities", message)
    }

    /** Replaces the message with the id [messageId]. */
    suspend fun update(
        chat: MsTeamsChat,
        messageId: String,
        message: JsonObject,
    ) {
        connector("PUT", chat.serviceUrl, "/${chat.id.segment()}/activities/${messageId.segment()}", message)
    }

    private suspend fun connector(
        method: String,
        serviceUrl: String,
        path: String,
        body: JsonObject,
    ) = call("conversations", MicrosoftApi.CONNECTOR, "${serviceUrl.trim().trimEnd('/')}/v3/conversations$path") {
        header("Content-Type", "application/json; charset=utf-8")
        method(method, HttpRequest.BodyPublishers.ofString(body.toString()))
    }

    private suspend fun graph(path: String) = call("users", MicrosoftApi.GRAPH, "${teams.graphUrl.trim().trimEnd('/')}/$path") { GET() }

    private suspend fun call(
        name: String,
        api: MicrosoftApi,
        url: String,
        more: HttpRequest.Builder.() -> Unit,
    ): JsonObject {
        val request =
            HttpRequest
                .newBuilder(URI(url))
                .timeout(Duration.ofSeconds(10))
                .header("Authorization", "Bearer ${tokens.token(api)}")
                .apply(more)
                .build()
        val answer =
            try {
                http.sendWithinLimit(request)
            } catch (e: IOException) {
                throw MsTeamsException(name, "unreachable", e)
            }
        val body = runCatching { JSON.parseToJsonElement(answer.body().ifBlank { "{}" }).jsonObject }.getOrNull()
        if (answer.statusCode() !in 200..299) {
            throw MsTeamsException(name, body?.child("error")?.text("code") ?: "http_${answer.statusCode()}", status = answer.statusCode())
        }
        return body ?: throw MsTeamsException(name, "invalid_answer")
    }

    private fun JsonObject.member(): MsTeamsMember? {
        val email = text("mail") ?: text("userPrincipalName")
        return if (text("userType") == "Member" && flag("accountEnabled") && email != null) {
            MsTeamsMember(UUID.fromString(text("id")), email)
        } else {
            null
        }
    }

    private fun String.segment() = UriUtils.encode(this, Charsets.UTF_8)

    private companion object {
        const val FIELDS = "\$select=id,mail,userPrincipalName,userType,accountEnabled"
    }
}
