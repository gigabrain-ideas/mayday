package mayday.organization.application.security

import com.google.protobuf.Empty
import io.grpc.Status
import mayday.ServerContract
import mayday.api.v1.AuthServiceGrpcKt
import mayday.organization.domain.model.TeamRole
import mayday.shared.domain.model.Ids
import mayday.shared.infrastructure.testcontainers.Keycloak
import mayday.suspendTest
import org.springframework.test.context.TestPropertySource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * Group claims in real Keycloak access tokens decide teams and roles at sign-in. The same code serves Entra ID, Okta, Auth0 and
 * Google: only MAYDAY_GROUPS_CLAIM changes. Each test creates its own realm users and groups, because test workers share the realm.
 * The SCIM contract uses the same context.
 */
@TestPropertySource(
    properties = ["mayday.test.context=identity-provisioning", "mayday.groups.auto-create=true", "mayday.groups.owner-suffix=-owners"],
)
class GroupSyncContractTest : ServerContract() {
    private val authn by lazy { AuthServiceGrpcKt.AuthServiceCoroutineStub(channel) }

    private suspend fun signIn(username: String) = authn.getMe(Empty.getDefaultInstance(), bearer(Keycloak.freshToken(username)))

    @Test
    fun `identity provider groups create a team at sign-in, give roles, and later group changes follow at the next sign-in`() =
        suspendTest {
            val id = Ids.new().toString().take(8)
            val group = "oncall-$id"
            val (owner, member) = "owner-$id" to "member-$id"
            Keycloak.createGroup(group)
            Keycloak.createGroup("$group-owners")
            Keycloak.createUser(owner, listOf(group, "$group-owners"))
            Keycloak.createUser(member, listOf(group))

            signIn(owner)
            val team = directoryService.teams().single { group in it.memberGroups }
            assertEquals(setOf("$group-owners"), team.ownerGroups)
            assertEquals(TeamRole.ADMIN, userRepository.byEmail("$owner@example.com")!!.teams[team.id])
            signIn(member)
            assertEquals(TeamRole.MEMBER, userRepository.byEmail("$member@example.com")!!.teams[team.id])

            Keycloak.setMembership(owner, "$group-owners", false)
            signIn(owner)
            assertEquals(TeamRole.MEMBER, userRepository.byEmail("$owner@example.com")!!.teams[team.id])
            Keycloak.setMembership(member, group, false)
            signIn(member)
            assertNull(userRepository.byEmail("$member@example.com")!!.teams[team.id])
        }

    @Test
    fun `a person with an unverified email cannot take over an account that Mayday already has`() =
        suspendTest {
            assertStatus(Status.Code.PERMISSION_DENIED, "forbidden") { signIn("eve") }
            assertNull(userRepository.byEmail("admin@example.com")!!.externalId, "the account stays unlinked")
        }

    @Test
    fun `a person with a verified email links the account that an administrator created before the first sign-in`() =
        suspendTest {
            assertNull(userOf("lead").externalId)
            val me = signIn("lead")
            assertEquals(userOf("lead").id.toString(), me.user.id)
            assertEquals(TeamRole.ADMIN, userRepository.byEmail("lead@example.com")!!.teams[team.id], "the linked account keeps its teams")
        }
}
