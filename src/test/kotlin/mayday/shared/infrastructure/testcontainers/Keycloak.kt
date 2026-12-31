package mayday.shared.infrastructure.testcontainers

import dasniko.testcontainers.keycloak.KeycloakContainer
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonArray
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

    fun grant(
        form: List<Pair<String, String>>,
        endpoint: String = tokenUri,
    ): String {
        val body = form.joinToString("&") { (k, v) -> "$k=${URLEncoder.encode(v, Charsets.UTF_8)}" }
        val r =
            http.send(
                HttpRequest
                    .newBuilder(URI(endpoint))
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

    /** A new access token of a realm user with every Mayday scope. It carries the groups that the user has now. */
    fun freshToken(username: String): String =
        grant(
            listOf(
                "grant_type" to "password",
                "client_id" to TEST_CLIENT,
                "username" to username,
                "password" to "$username-password",
                "scope" to (listOf("openid") + SCOPES).joinToString(" "),
            ),
        )

    /** Creates a group of the realm, as an identity administrator does. Test workers share the realm: give it a unique name. */
    fun createGroup(name: String) = admin("POST", "/groups", """{"name":"$name"}""")

    /** Creates a realm user with a verified email "<username>@example.com", the password "<username>-password" and the [groups]. */
    fun createUser(
        username: String,
        groups: List<String>,
    ) = admin(
        "POST",
        "/users",
        """{"username":"$username","email":"$username@example.com","emailVerified":true,"enabled":true,
            "firstName":"$username","lastName":"Test","groups":[${groups.joinToString { "\"/$it\"" }}],
            "credentials":[{"type":"password","value":"$username-password","temporary":false}]}""",
    )

    /** Adds a realm user to a group or removes the user from it. */
    fun setMembership(
        username: String,
        group: String,
        member: Boolean,
    ) {
        val id =
            adminRead("/groups?search=$group&exact=true")
                .jsonArray
                .single()
                .jsonObject
                .getValue("id")
                .jsonPrimitive.content
        admin(if (member) "PUT" else "DELETE", "/users/${userId(username)}/groups/$id")
    }

    /** Ends each session of a realm user, as an identity administrator does. The refresh tokens of the user stop working. */
    fun endSessions(username: String) = admin("POST", "/users/${userId(username)}/logout")

    private fun userId(username: String) =
        adminRead("/users?username=$username&exact=true")
            .jsonArray
            .single()
            .jsonObject
            .getValue("id")
            .jsonPrimitive.content

    private fun adminToken() =
        grant(
            listOf("grant_type" to "password", "client_id" to "admin-cli", "username" to ADMIN, "password" to ADMIN),
            "${url.trimEnd('/')}/realms/master/protocol/openid-connect/token",
        )

    private fun adminRequest(path: String) =
        HttpRequest.newBuilder(URI("${url.trimEnd('/')}/admin/realms/$REALM$path")).header("Authorization", "Bearer ${adminToken()}")

    private fun admin(
        method: String,
        path: String,
        json: String? = null,
    ) {
        val body = json?.let { HttpRequest.BodyPublishers.ofString(it) } ?: HttpRequest.BodyPublishers.noBody()
        val r =
            http.send(
                adminRequest(path).header("Content-Type", "application/json").method(method, body).build(),
                HttpResponse.BodyHandlers.ofString(),
            )
        check(r.statusCode() in 200..299) { "Keycloak admin $method $path answered ${r.statusCode()} ${r.body()}" }
    }

    private fun adminRead(path: String) =
        JSON.parseToJsonElement(http.send(adminRequest(path).GET().build(), HttpResponse.BodyHandlers.ofString()).body())

    /** The admin of the master realm: the default of the Keycloak container and of the Keycloak that CI starts. */
    private const val ADMIN = "admin"
}
