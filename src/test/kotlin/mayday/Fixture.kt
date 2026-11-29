package mayday

import mayday.infrastructure.inmemory.ExtraTools

import java.time.Clock
import java.time.Instant
import kotlinx.coroutines.runBlocking
import mayday.adapters.memory.MemoryStore
import mayday.agents.AgentRun
import mayday.agents.AgentService
import mayday.agents.LlmInput
import mayday.infrastructure.inmemory.RecordingDispatcher
import mayday.agents.RunRepository
import mayday.infrastructure.inmemory.ScriptedLlm
import mayday.infrastructure.inmemory.RecordingSink
import mayday.directory.ports.primary.Directory
import mayday.infrastructure.inmemory.RecordingPager
import mayday.identity.IdentityService
import mayday.identity.OrgRole
import mayday.identity.Principal
import mayday.identity.TeamRole
import mayday.identity.User
import mayday.identity.UserRepository
import mayday.policy.domain.logic.PolicyService
import mayday.shared.domain.model.Ids
import mayday.shared.ports.secondary.EventBus
import org.springframework.boot.test.context.TestComponent
import org.springframework.context.annotation.Lazy

/** The seed data of a [ComponentTest]: one project, two teams, four users, and the recording adapters. */
@TestComponent
@Lazy
class Fixture(
    val store: MemoryStore,
    val directory: Directory,
    val users: UserRepository,
    val runs: RunRepository,
    val identity: IdentityService,
    val agents: AgentService,
    val policy: PolicyService,
    val events: EventBus,
    val clock: Clock,
    val llm: ScriptedLlm,
    val dispatcher: RecordingDispatcher,
    val pager: RecordingPager,
    val auditSink: RecordingSink,
    val extraTools: ExtraTools,
) {
    val project = runBlocking { agents.ensureInternalAgent(); directory.createProject("Payments", "payments") }
    val team = runBlocking { directory.createTeam("Checkout", "checkout", project.id) }
    val other = runBlocking { directory.createTeam("SRE", "sre", null) }

    private fun user(email: String, role: OrgRole, teams: Map<String, TeamRole> = emptyMap()) =
        User(Ids.new(), email, email.substringBefore('@'), role, teams, emptySet(), createdAt = Instant.now()).also { runBlocking { users.save(it) } }

    val adminUser = user("admin@example.com", OrgRole.ADMIN)
    val teamAdminUser = user("lead@example.com", OrgRole.MEMBER, mapOf(team.id to TeamRole.ADMIN))
    val memberUser = user("member@example.com", OrgRole.MEMBER, mapOf(team.id to TeamRole.MEMBER))
    val viewerUser = user("viewer@example.com", OrgRole.VIEWER)

    val admin: Principal get() = identity.principalForUser(adminUser)
    val lead: Principal get() = identity.principalForUser(teamAdminUser)
    val member: Principal get() = identity.principalForUser(memberUser)
    val viewer: Principal get() = identity.principalForUser(viewerUser)

    suspend fun enableLlm() = agents.updateLlm(admin, LlmInput(apiKey = "sk-test", enabled = true))

    suspend fun awaitRun(id: String, timeoutMs: Long = 5000): AgentRun {
        eventually(timeoutMs, "run $id did not finish") { runs.get(id)!!.status.terminal }
        return runs.get(id)!!
    }
}
