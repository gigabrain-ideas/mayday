package mayday.shared.infrastructure.testcontainers

import com.nimbusds.jose.JOSEObjectType
import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.JWSHeader
import com.nimbusds.jose.crypto.RSASSASigner
import com.nimbusds.jose.jwk.RSAKey
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator
import com.nimbusds.jwt.JWTClaimsSet
import com.nimbusds.jwt.SignedJWT
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import mayday.shared.infrastructure.json.JSON
import mayday.shared.infrastructure.json.text
import mayday.shared.infrastructure.msteams.MsTeamsProperties
import java.net.URLDecoder
import java.time.Instant
import java.util.Date
import java.util.UUID

/**
 * The servers behind a Teams bot, played by WireMock in a container: Microsoft Entra, Microsoft Graph and the Bot Connector. Microsoft offers
 * no server for tests. They answer as learn.microsoft.com describes and keep each call. They prove what Mayday sends and accepts; only a real
 * tenant proves that Teams shows it.
 */
object MsTeams {
    const val APP_ID = "0b0a0000-0000-4000-8000-000000000001"
    const val TENANT_ID = "7e0a0000-0000-4000-8000-000000000002"
    const val CLIENT_SECRET = "teams-client-secret"
    private const val GRAPH_TOKEN = "graph-token"
    private const val CONNECTOR_TOKEN = "connector-token"

    /** Signs for Teams, as the key set of Microsoft says. */
    val key: RSAKey = RSAKeyGenerator(2048).keyID("teams").generate()

    /** Signs only for the web chat of the Azure portal. */
    val webChatKey: RSAKey = RSAKeyGenerator(2048).keyID("webchat").generate()

    val serviceUrl: String get() = "${WireMock.url}/teams"

    fun properties(clientSecret: String = CLIENT_SECRET) =
        MsTeamsProperties(
            APP_ID,
            clientSecret,
            TENANT_ID,
            serviceUrl,
            "${WireMock.url}/graph",
            "${WireMock.url}/login",
            "${WireMock.url}/keys",
        )

    /** No calls, and an organization that nobody joined. */
    fun reset() {
        WireMock.reset()
        token("https%3A%2F%2Fapi.botframework.com%2F.default", CONNECTOR_TOKEN)
        token("https%3A%2F%2Fgraph.microsoft.com%2F.default", GRAPH_TOKEN)
        stub("POST", "/login/.*", """{"error":"invalid_client"}""", status = 401, priority = 9)
        val keys = JsonObject(mapOf("keys" to JsonArray(listOf(key.endorsedFor("msteams"), webChatKey.endorsedFor("webchat")))))
        stub("GET", "/keys", keys.toString())
        stub("GET", "/graph/users/.*", """{"error":{"code":"Request_ResourceNotFound"}}""", status = 404, priority = 9)
        stub("GET", "/graph/users", """{"value":[]}""", priority = 9)
        stub("POST", "/teams/v3/conversations/.*", """{"id":"sent"}""", status = 201, priority = 9)
        stub("PUT", "/teams/v3/conversations/.*", """{"id":"updated"}""", priority = 9)
        needToken("/graph/.*", GRAPH_TOKEN)
        needToken("/teams/.*", CONNECTOR_TOKEN)
    }

    /** An account of the organization. The person has the Teams app, so a chat with them opens. */
    fun member(
        id: UUID,
        email: String?,
        principalName: String = email!!,
        type: String = "Member",
        enabled: Boolean = true,
        searchedAs: String = email ?: principalName,
        installed: Boolean = true,
    ) {
        val mail = email?.let { "\"$it\"" }
        val user = """{"id":"$id","mail":$mail,"userPrincipalName":"$principalName","userType":"$type","accountEnabled":$enabled}"""
        stub("GET", "/graph/users/$id", user)
        val quoted = "'" + searchedAs.replace("'", "''") + "'"
        val filter = JsonPrimitive("mail eq $quoted or userPrincipalName eq $quoted")
        WireMock.stub(
            """{"priority":5,"request":{"method":"GET","urlPath":"/graph/users","queryParameters":{"${'$'}filter":{"equalTo":$filter}}},
                "response":{"status":200,"body":${JsonPrimitive("""{"value":[$user]}""")}}}""",
        )
        val (status, answer) =
            if (installed) 201 to """{"id":"${chat(id)}"}""" else 403 to """{"error":{"code":"ForbiddenOperationException"}}"""
        WireMock.stub(
            """{"priority":5,"request":{"method":"POST","urlPath":"/teams/v3/conversations","bodyPatterns":[{"matchesJsonPath":
                "${'$'}[?(@.members[0].id == '$id' && @.bot.id == '28:$APP_ID' && @.channelData.tenant.id == '$TENANT_ID')]"}]},
                "response":{"status":$status,"body":${JsonPrimitive(answer)}}}""",
        )
    }

    /** The id of the personal chat with a person. Teams uses characters that a path needs encoded. */
    fun chat(person: UUID) = "a:$person/1"

    fun stub(
        method: String,
        path: String,
        body: String,
        status: Int = 200,
        headers: Map<String, String> = emptyMap(),
        priority: Int = 5,
        once: Boolean = false,
    ) {
        val fields = JsonObject(headers.mapValues { JsonPrimitive(it.value) })
        val scenario = if (once) """"scenarioName":"once","requiredScenarioState":"Started","newScenarioState":"done",""" else ""
        WireMock.stub(
            """{$scenario"priority":$priority,"request":{"method":"$method","urlPathPattern":"$path"},
                "response":{"status":$status,"headers":$fields,"body":${JsonPrimitive(body)}}}""",
        )
    }

    /** What Mayday wrote in the chat with [person]: the new messages, or with PUT the changed ones by message id. */
    fun messages(
        person: UUID,
        method: String = "POST",
    ): List<Pair<String, JsonObject>> =
        WireMock
            .requests("/teams/v3/conversations/")
            .filter { it.text("method") == method }
            .map { it.text("url")!!.substringAfter("/conversations/").split("/") to JSON.parseToJsonElement(it.text("body")!!).jsonObject }
            .filter { (path, _) -> decode(path[0]) == chat(person) && path[1] == "activities" }
            .map { (path, message) -> decode(path.getOrElse(2) { "" }) to message }

    /** The token that Microsoft sends with each request. */
    fun requestToken(
        signedBy: RSAKey = key,
        issuer: String = "https://api.botframework.com",
        audience: String = APP_ID,
        expires: Instant = Instant.now().plusSeconds(3600),
        serviceUrl: String = this.serviceUrl,
        serviceUrlClaim: String = "serviceurl",
    ): String {
        val claims =
            JWTClaimsSet
                .Builder()
                .issuer(issuer)
                .audience(audience)
                .notBeforeTime(Date.from(expires.minusSeconds(7200)))
                .expirationTime(Date.from(expires))
                .claim(serviceUrlClaim, serviceUrl)
                .build()
        val header =
            JWSHeader
                .Builder(JWSAlgorithm.RS256)
                .keyID(signedBy.keyID)
                .type(JOSEObjectType.JWT)
                .build()
        return SignedJWT(header, claims).apply { sign(RSASSASigner(signedBy)) }.serialize()
    }

    private fun RSAKey.endorsedFor(product: String): JsonObject {
        val publicKey = JSON.parseToJsonElement(toPublicJWK().toJSONString()).jsonObject
        return JsonObject(publicKey + ("endorsements" to JsonArray(listOf(JsonPrimitive(product)))))
    }

    private fun token(
        scope: String,
        value: String,
    ) = WireMock.stub(
        """{"priority":5,"request":{"method":"POST","urlPath":"/login/$TENANT_ID/oauth2/v2.0/token","bodyPatterns":[
            {"contains":"grant_type=client_credentials"},{"contains":"client_id=$APP_ID"},{"contains":"client_secret=$CLIENT_SECRET"},{"contains":"scope=$scope"}]},
            "response":{"status":200,"headers":{"Content-Type":"application/json"},
            "body":"{\"token_type\":\"Bearer\",\"expires_in\":3600,\"access_token\":\"$value\"}"}}""",
    )

    private fun needToken(
        path: String,
        token: String,
    ) = WireMock.stub(
        """{"priority":1,"request":{"urlPathPattern":"$path","headers":{"Authorization":{"doesNotMatch":"Bearer $token"}}},
            "response":{"status":401,"body":"{\"error\":{\"code\":\"Unauthorized\"}}"}}""",
    )

    private fun decode(s: String) = URLDecoder.decode(s, Charsets.UTF_8)
}

/** The text of each line of the card. */
fun JsonObject.cardLines(): List<String> =
    card()
        .objects("body")
        .flatMap { it.objects("inlines") }
        .map { it.text("text")!! }

/** Each button of the card: what it sends with a press, or the address it opens. */
fun JsonObject.cardButtons(): List<String> =
    card().objects("actions").map {
        when (val type = it.text("type")) {
            "Action.Execute" -> "${it.text("verb")} ${it.getValue("data").jsonObject.text("value")}"
            "Action.OpenUrl" -> it.text("url")!!
            else -> error("Mayday has no answer to a button of the type $type")
        }
    }

fun JsonObject.card(): JsonObject {
    val attachment = objects("attachments").single()
    check(attachment.text("contentType") == "application/vnd.microsoft.card.adaptive") { "Teams shows no card for this attachment" }
    return attachment.getValue("content").jsonObject
}

fun JsonObject.objects(key: String): List<JsonObject> = (getValue(key) as JsonArray).map { it.jsonObject }
