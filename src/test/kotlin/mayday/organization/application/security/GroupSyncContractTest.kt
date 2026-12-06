package mayday.organization.application.security

import com.google.protobuf.Empty
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mayday.ServerContract
import mayday.api.v1.AuthServiceGrpcKt
import mayday.organization.domain.model.TeamRole
import mayday.shared.infrastructure.json.JSON
import mayday.shared.infrastructure.testcontainers.Keycloak
import mayday.suspendTest
import org.springframework.test.context.TestPropertySource
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * Sign-in group claims of real Keycloak access tokens. The same code path serves Entra ID, Okta, Auth0 and Google: only
 * MAYDAY_GROUPS_CLAIM changes.
 */
@TestPropertySource(
    properties = [
        "mayday.test.context=group-sync",
        "mayday.groups.auto-create=true",
        "mayday.groups.filter=^oncall-",
        "mayday.groups.owner-suffix=-owners",
    ],
)
class GroupSyncContractTest : ServerContract() {
    private val client = HttpClient.newHttpClient()
    private val authn by lazy { AuthServiceGrpcKt.AuthServiceCoroutineStub(channel) }

    private fun form(vararg pairs: Pair<String, String>) =
        pairs.joinToString("&") {
            "${it.first}=${URLEncoder.encode(it.second, Charsets.UTF_8)}"
        }

    private fun post(
        url: String,
        body: String,
        bearer: String? = null,
    ): String {
        val b =
            HttpRequest
                .newBuilder(
                    URI(url),
                ).header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(body))
        bearer?.let { b.header("Authorization", "Bearer $it") }
        val r = client.send(b.build(), HttpResponse.BodyHandlers.ofString())
        check(r.statusCode() in 200..299) { "POST $url answered ${r.statusCode()}: ${r.body()}" }
        return r.body()
    }

    private val root get() = Keycloak.container.authServerUrl.trimEnd('/')

    private fun accessToken(user: String): String =
        Keycloak.grant(
            listOf(
                "grant_type" to "password",
                "client_id" to Keycloak.TEST_CLIENT,
                "username" to user,
                "password" to "$user-password",
                "scope" to (listOf("openid") + Keycloak.SCOPES).joinToString(" "),
            ),
        )

    /** Adds a user to a group or removes it with the Keycloak admin API, as an identity administrator would. */
    private fun membership(
        username: String,
        group: String,
        member: Boolean,
    ) {
        val admin =
            JSON
                .parseToJsonElement(
                    post(
                        "$root/realms/master/protocol/openid-connect/token",
                        form(
                            "grant_type" to "password",
                            "client_id" to "admin-cli",
                            "username" to Keycloak.container.adminUsername,
                            "password" to Keycloak.container.adminPassword,
                        ),
                    ),
                ).jsonObject["access_token"]!!
                .jsonPrimitive.content

        fun get(path: String) =
            JSON
                .parseToJsonElement(
                    client
                        .send(
                            HttpRequest
                                .newBuilder(URI("$root/admin/realms/mayday$path"))
                                .header("Authorization", "Bearer $admin")
                                .build(),
                            HttpResponse.BodyHandlers.ofString(),
                        ).body(),
                ).jsonArray
        val userId =
            get("/users?username=$username&exact=true")
                .single()
                .jsonObject["id"]!!
                .jsonPrimitive.content
        val groupId =
            get("/groups?search=$group&exact=true")
                .single {
                    it.jsonObject["name"]!!.jsonPrimitive.content == group
                }.jsonObject["id"]!!
                .jsonPrimitive.content
        val req =
            HttpRequest
                .newBuilder(
                    URI("$root/admin/realms/mayday/users/$userId/groups/$groupId"),
                ).header("Authorization", "Bearer $admin")
        val r =
            client.send(
                (if (member) req.PUT(HttpRequest.BodyPublishers.noBody()) else req.DELETE()).build(),
                HttpResponse.BodyHandlers.ofString(),
            )
        check(r.statusCode() == 204) { "group membership answered ${r.statusCode()}" }
    }

    @Test
    fun `groups in the access token create teams, give roles and follow later changes`() =
        suspendTest {
            try {
                groupChanges()
            } finally {
                membership("ana", "oncall-payments-owners", true)
                membership("ben", "oncall-payments", true)
            }
        }

    private suspend fun groupChanges() {
        val anaMe = authn.getMe(Empty.getDefaultInstance(), bearer(accessToken("ana")))
        val team = directoryService.teams().single { "oncall-payments" in it.memberGroups }
        assertEquals(setOf("oncall-payments-owners"), team.ownerGroups)
        assertEquals(null, directoryService.teams().firstOrNull { "staff" in it.groups }, "groups outside the filter create no team")
        val ana = userRepository.byEmail("ana@example.com")!!
        assertEquals("ana@example.com", anaMe.user.email)
        assertEquals(TeamRole.ADMIN, ana.teams[team.id])

        authn.getMe(Empty.getDefaultInstance(), bearer(accessToken("ben")))
        assertEquals(TeamRole.MEMBER, userRepository.byEmail("ben@example.com")!!.teams[team.id])

        membership("ana", "oncall-payments-owners", false)
        authn.getMe(Empty.getDefaultInstance(), bearer(accessToken("ana")))
        assertEquals(TeamRole.MEMBER, userRepository.byEmail("ana@example.com")!!.teams[team.id])

        membership("ben", "oncall-payments", false)
        authn.getMe(Empty.getDefaultInstance(), bearer(accessToken("ben")))
        assertNull(userRepository.byEmail("ben@example.com")!!.teams[team.id])
    }

    @Test
    fun `an unverified email cannot take over an account that Mayday already has`() =
        suspendTest {
            assertStatus(
                io.grpc.Status.Code.PERMISSION_DENIED,
                "forbidden",
            ) { authn.getMe(Empty.getDefaultInstance(), bearer(accessToken("eve"))) }
            assertNull(userRepository.byEmail("admin@example.com")!!.externalId, "the account stays unlinked")
        }

    @Test
    fun `a verified email links an account that was created before the first sign-in`() =
        suspendTest {
            assertNull(userOf("lead").externalId)
            val me = authn.getMe(Empty.getDefaultInstance(), bearer(accessToken("lead")))
            assertEquals(userOf("lead").id.toString(), me.user.id)
            assertEquals(TeamRole.ADMIN, userRepository.byEmail("lead@example.com")!!.teams[team.id], "the linked account keeps its teams")
        }
}
