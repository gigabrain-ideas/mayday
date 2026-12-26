package mayday

import kotlinx.coroutines.runBlocking
import mayday.agents.domain.model.AgentRun
import mayday.agents.domain.model.LlmInput
import mayday.agents.domain.primary.Agents
import mayday.agents.domain.primary.LlmSettings
import mayday.agents.domain.secondary.RunRepository
import mayday.agents.domain.secondary.inmemory.ExtraTools
import mayday.agents.domain.secondary.inmemory.RecordingDispatcher
import mayday.agents.domain.secondary.inmemory.ScriptedLlm
import mayday.audit.domain.secondary.inmemory.RecordingSink
import mayday.oncall.domain.secondary.inmemory.RecordingPager
import mayday.organization.domain.model.OrgRole
import mayday.organization.domain.model.Principal
import mayday.organization.domain.model.TeamRole
import mayday.organization.domain.model.User
import mayday.organization.domain.primary.Identity
import mayday.organization.domain.primary.Organization
import mayday.organization.domain.primary.OrganizationAdmin
import mayday.organization.domain.secondary.UserRepository
import mayday.organization.domain.secondary.inmemory.RecordingDelegations
import mayday.organization.domain.services.asCaller
import mayday.policy.domain.services.PolicyService
import mayday.shared.domain.model.Ids
import mayday.shared.domain.secondary.EventBus
import mayday.shared.domain.secondary.Store
import org.springframework.boot.test.context.TestComponent
import org.springframework.context.annotation.Lazy
import java.time.Clock
import java.time.Instant
import java.util.UUID

/** The seed data of a [ComponentTest]: one project, two teams, four users, and the recording adapters. */
@TestComponent
@Lazy
class Fixture(
    val store: Store,
    val directory: Organization,
    val organization: OrganizationAdmin,
    val users: UserRepository,
    val runs: RunRepository,
    val identity: Identity,
    val agents: Agents,
    val llmSettings: LlmSettings,
    val policy: PolicyService,
    val events: EventBus,
    val clock: Clock,
    val llm: ScriptedLlm,
    val dispatcher: RecordingDispatcher,
    val pager: RecordingPager,
    val auditSink: RecordingSink,
    val extraTools: ExtraTools,
    val delegations: RecordingDelegations,
    private val background: BackgroundWork,
) : Resettable {
    private inner class Seed {
        val project =
            runBlocking {
                agents.ensureInternalAgent()
                asCaller(Principal.system) { organization.createProject("Payments") }
            }
        val team = runBlocking { asCaller(Principal.system) { organization.createTeam("Checkout", "checkout", project.id) } }
        val other = runBlocking { asCaller(Principal.system) { organization.createTeam("SRE", "sre", null) } }
        val adminUser = user("admin@example.com", OrgRole.ADMIN)
        val teamAdminUser = user("lead@example.com", OrgRole.MEMBER, mapOf(team.id to TeamRole.ADMIN))
        val memberUser = user("member@example.com", OrgRole.MEMBER, mapOf(team.id to TeamRole.MEMBER))
        val viewerUser = user("viewer@example.com", OrgRole.VIEWER)
    }

    @Volatile private var seed: Seed? = null
    private val seeded: Seed get() = seed ?: synchronized(this) { seed ?: Seed().also { seed = it } }

    /** The next access seeds again. [ResetState] calls it before each test, after it empties the store. */
    override fun reset() {
        seed = null
    }

    fun seed() {
        seeded
    }

    private fun user(
        email: String,
        role: OrgRole,
        teams: Map<UUID, TeamRole> = emptyMap(),
    ) = User(Ids.new(), email, email.substringBefore('@'), role, teams, emptySet(), createdAt = Instant.now()).also {
        runBlocking { users.save(it) }
    }

    val project get() = seeded.project
    val team get() = seeded.team
    val other get() = seeded.other
    val adminUser get() = seeded.adminUser
    val teamAdminUser get() = seeded.teamAdminUser
    val memberUser get() = seeded.memberUser
    val viewerUser get() = seeded.viewerUser

    val admin: Principal get() = signedIn(adminUser)
    val lead: Principal get() = signedIn(teamAdminUser)
    val member: Principal get() = signedIn(memberUser)
    val viewer: Principal get() = signedIn(viewerUser)

    /** The principal of a person who signed in: it carries the access token that agent runs exchange. */
    fun signedIn(user: User): Principal = identity.principalForUser(user)

    suspend fun enableLlm() = asCaller(admin) { llmSettings.updateLlm(LlmInput(apiKey = "sk-test", enabled = true)) }

    suspend fun awaitRun(
        id: UUID,
        timeoutMs: Long = 5000,
    ): AgentRun {
        eventually(timeoutMs, "run $id did not finish") { runs.get(id)!!.status.terminal }
        background.awaitIdle(timeoutMs)
        return runs.get(id)!!
    }

    /** Returns when the alert triggers, push deliveries and agent runs that the test started are done. */
    suspend fun awaitBackground() = background.awaitIdle()
}
