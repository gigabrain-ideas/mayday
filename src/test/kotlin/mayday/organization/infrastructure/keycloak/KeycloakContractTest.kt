package mayday.organization.infrastructure.keycloak

import kotlinx.coroutines.runBlocking
import mayday.organization.application.security.SignIn
import mayday.organization.domain.model.Principal
import mayday.organization.domain.model.TokenScope
import mayday.organization.domain.model.client
import mayday.organization.domain.model.displayName
import mayday.organization.domain.model.email
import mayday.organization.domain.model.emailVerified
import mayday.organization.domain.model.externalId
import mayday.organization.domain.model.groups
import mayday.organization.domain.model.integrationClient
import mayday.organization.domain.model.scopes
import mayday.organization.domain.model.serviceAccount
import mayday.organization.domain.services.CallerToken
import mayday.organization.domain.services.asCaller
import mayday.shared.domain.model.Forbidden
import mayday.shared.infrastructure.testcontainers.Keycloak
import mayday.shared.infrastructure.testcontainers.KeycloakTest
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.security.oauth2.jwt.JwtDecoder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The identity provider adapter against a real Keycloak: claims of real access tokens and standard token exchange. */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.NONE,
    properties = ["mayday.data-dir=none", "mayday.audit.sinks=none", "spring.grpc.server.port=0"],
)
@KeycloakTest
class KeycloakContractTest {
    @Autowired lateinit var decoder: JwtDecoder

    @Autowired lateinit var delegations: KeycloakDelegationTokens

    @Autowired lateinit var signIn: SignIn

    private fun read(token: String) = decoder.decode(token)

    @Test
    fun `a person's token names the account, the verified email, the groups and the scopes`() {
        val c = read(Keycloak.token("ana"))
        assertTrue(c.externalId.startsWith("${Keycloak.issuer}|"))
        assertEquals("ana@example.com", c.email)
        assertTrue(c.emailVerified)
        assertEquals("Ana Responder", c.displayName)
        assertEquals(setOf("oncall-payments", "oncall-payments-owners", "staff"), groups(c.claims, "groups"))
        assertEquals(TokenScope.entries.toSet(), c.scopes)
        assertEquals(Keycloak.TEST_CLIENT, c.client)
        assertFalse(c.serviceAccount)
        assertFalse(delegations.issued(c))
    }

    @Test
    fun `an email that the provider did not verify stays unverified`() {
        val c = read(Keycloak.token("eve"))
        assertEquals("admin@example.com", c.email)
        assertFalse(c.emailVerified)
        assertEquals(emptySet(), groups(c.claims, "groups"))
    }

    @Test
    fun `a client credentials token with only the alert scope is an integration of its client`() {
        val c = read(Keycloak.clientToken("alertmanager"))
        assertTrue(c.serviceAccount)
        assertEquals("alertmanager", c.client)
        assertEquals(setOf(TokenScope.ALERTS_INGEST), c.scopes)
        assertEquals("alertmanager", c.integrationClient)
    }

    @Test
    fun `an agent service account with more scopes is no integration`() {
        val c = read(Keycloak.clientToken("agent-bot"))
        assertTrue(c.serviceAccount)
        assertNull(c.integrationClient)
    }

    @Test
    fun `token exchange issues a run token with fewer scopes that names its delegation`() =
        runBlocking {
            val d =
                asCaller(
                    signIn.of(decoder.decode(Keycloak.token("lead"))),
                ) { delegations.exchange(setOf(TokenScope.READ, TokenScope.WRITE)) }!!
            val c = read(d.token)
            assertTrue(delegations.issued(c))
            assertEquals(d.id, c.id)
            assertEquals(setOf(TokenScope.READ, TokenScope.WRITE), c.scopes)
            assertEquals("lead@example.com", c.email)
            assertFalse(c.serviceAccount)
        }

    @Test
    fun `the provider refuses to exchange a token that is not a token`() {
        val forged =
            Jwt
                .withTokenValue("not-a-token")
                .header("alg", "none")
                .claim("sub", "nobody")
                .build()
        assertFailsWith<Forbidden> {
            runBlocking { asCaller(CallerToken(Principal.system, jwt = forged)) { delegations.exchange(setOf(TokenScope.READ)) } }
        }
    }

    @Test
    fun `the groups claim is read from a list, a nested path or a string`() {
        assertEquals(setOf("a", "b"), groups(mapOf("groups" to listOf("a", "b", " ")), "groups"))
        assertEquals(setOf("ops"), groups(mapOf("realm_access" to mapOf("roles" to listOf("ops"))), "realm_access.roles"))
        assertEquals(setOf("a", "b"), groups(mapOf("groups" to "a,b"), "groups"))
        assertEquals(emptySet(), groups(mapOf("groups" to emptyList<String>()), "groups"))
    }

    @Test
    fun `a missing claim means no groups because providers leave it out for users without groups`() {
        assertEquals(emptySet(), groups(mapOf("sub" to "x"), "groups"))
        assertEquals(emptySet(), groups(mapOf("realm_access" to emptyMap<String, Any>()), "realm_access.roles"))
    }

    @Test
    fun `a blank claim name or a group overage means unknown groups`() {
        assertNull(groups(mapOf("groups" to listOf("a")), " "))
        assertNull(groups(mapOf("_claim_names" to mapOf("groups" to "src1")), "groups"))
    }
}
