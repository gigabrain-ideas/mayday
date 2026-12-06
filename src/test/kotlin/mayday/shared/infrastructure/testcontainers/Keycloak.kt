package mayday.shared.infrastructure.testcontainers

import dasniko.testcontainers.keycloak.KeycloakContainer
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mayday.eventually
import mayday.shared.infrastructure.json.JSON
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.util.concurrent.ConcurrentHashMap

/**
 * One Keycloak for the whole test run, with the realm of src/test/resources/keycloak. Tokens come from the real token endpoint.
 * MAYDAY_TEST_KEYCLOAK_URL points the tests at a Keycloak that runs already (CI starts one for all test workers); else a container starts.
 */
object Keycloak {
    const val IMAGE = "quay.io/keycloak/keycloak:26.8.2"
    const val REALM = "mayday"
    const val CLIENT = "mayday"
    const val CLIENT_SECRET = "mayday-secret"

    /** Public client of the tests for the password grant. */
    const val TEST_CLIENT = "mayday-test"

    private val url: String by lazy {
        System.getenv("MAYDAY_TEST_KEYCLOAK_URL")?.takeIf { it.isNotBlank() }?.also { awaitRealm(it) }
            ?: KeycloakContainer(IMAGE).withRealmImportFile("/keycloak/mayday-realm.json").also { it.start() }.authServerUrl
    }

    private fun awaitRealm(url: String) {
        val realm = HttpRequest.newBuilder(URI("${url.trimEnd('/')}/realms/$REALM")).build()
        runBlocking {
            eventually(180_000, "Keycloak at $url has no realm $REALM after 3 minutes") {
                runCatching { http.send(realm, HttpResponse.BodyHandlers.discarding()).statusCode() }.getOrNull() == 200
            }
        }
    }

    val issuer: String get() = "${url.trimEnd('/')}/realms/$REALM"
    val tokenUri: String get() = "$issuer/protocol/openid-connect/token"

    private val http = HttpClient.newHttpClient()
    private val cache = ConcurrentHashMap<String, String>()

    val SCOPES = listOf("mayday.read", "mayday.write", "mayday.admin", "mayday.alerts", "mayday.scim")

    /** The access token of a realm user (password grant) with the OAuth [scopes]. The password of each user is "<username>-password". */
    fun token(
        username: String,
        scopes: List<String> = SCOPES,
    ): String =
        cache.computeIfAbsent("$TEST_CLIENT/$username/$scopes") {
            grant(
                listOf(
                    "grant_type" to "password",
                    "client_id" to TEST_CLIENT,
                    "username" to username,
                    "password" to "$username-password",
                    "scope" to (listOf("openid") + scopes).joinToString(" "),
                ),
            )
        }

    /** A read token of a realm user that expires 4 seconds after it is issued. */
    fun shortToken(username: String): String =
        grant(
            listOf(
                "grant_type" to "password",
                "client_id" to "$TEST_CLIENT-short",
                "username" to username,
                "password" to "$username-password",
                "scope" to "openid",
            ),
        )

    /** The token of a person who signs in through a confidential client, for example an agent that acts for the person. */
    fun tokenThrough(
        client: String,
        username: String,
    ): String =
        grant(
            listOf(
                "grant_type" to "password",
                "client_id" to client,
                "client_secret" to "$client-secret",
                "username" to username,
                "password" to "$username-password",
                "scope" to "openid",
            ),
        )

    /** The access token of a confidential client's service account (client credentials grant). The secret is "<client>-secret". */
    fun clientToken(client: String): String =
        cache.computeIfAbsent("$client/") {
            grant(listOf("grant_type" to "client_credentials", "client_id" to client, "client_secret" to "$client-secret"))
        }

    fun grant(form: List<Pair<String, String>>): String {
        val body = form.joinToString("&") { (k, v) -> "$k=${URLEncoder.encode(v, Charsets.UTF_8)}" }
        val r =
            http.send(
                HttpRequest
                    .newBuilder(URI(tokenUri))
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(HttpRequest.BodyPublishers.ofString(body))
                    .build(),
                HttpResponse.BodyHandlers.ofString(),
            )
        check(r.statusCode() == 200) { "Keycloak refused the grant: ${r.statusCode()} ${r.body()}" }
        return JSON
            .parseToJsonElement(r.body())
            .jsonObject
            .getValue("access_token")
            .jsonPrimitive.content
    }
}
