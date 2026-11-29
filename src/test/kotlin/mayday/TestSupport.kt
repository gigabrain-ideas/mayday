package mayday

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import mayday.adapters.memory.MemoryStore
import mayday.agents.AgentConfig
import mayday.agents.AgentDispatcher
import mayday.agents.DispatchPayload
import mayday.agents.LlmBlock
import mayday.agents.LlmMessage
import mayday.agents.LlmProvider
import mayday.agents.LlmProviderFactory
import mayday.agents.LlmRequest
import mayday.agents.LlmResponse
import mayday.agents.LlmRole
import mayday.agents.StopReason
import mayday.identity.OrgRole
import mayday.identity.Principal
import mayday.identity.TeamRole
import mayday.identity.User
import mayday.shared.domain.model.Ids
import mayday.adapters.memory.InProcessEventBus
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList

/** Runs a suspending test body on a real dispatcher, so background agent work and real-time waits behave as in production. */
fun suspendTest(block: suspend CoroutineScope.() -> Unit) {
    runBlocking(block = block)
}

/** Polls [condition] until it is true or the timeout ends. */
suspend fun eventually(timeoutMs: Long = 5000, message: String = "condition not met", condition: suspend () -> Boolean) {
    val end = System.currentTimeMillis() + timeoutMs
    while (System.currentTimeMillis() < end) {
        if (condition()) return
        delay(10)
    }
    error(message)
}

/** Scripted LLM: returns the queued responses in order and records the requests. */
class FakeLlm : LlmProvider, LlmProviderFactory {
    val requests = CopyOnWriteArrayList<LlmRequest>()
    val script = ArrayDeque<(LlmRequest) -> LlmResponse>()
    val auths = CopyOnWriteArrayList<mayday.agents.GatewayAuth>()

    /** When set, every call waits for it, like a slow or hanging gateway. */
    @Volatile var gate: kotlinx.coroutines.CompletableDeferred<Unit>? = null

    override fun create(config: mayday.agents.LlmConfig, auth: mayday.agents.GatewayAuth) = this.also { auths += auth }

    override suspend fun complete(request: LlmRequest): LlmResponse {
        requests += request
        gate?.await()
        val next = synchronized(script) { script.removeFirstOrNull() } ?: return text("done")
        return next(request)
    }

    fun toolCall(name: String, input: kotlinx.serialization.json.JsonObject) = synchronized(script) {
        script.addLast { LlmResponse(LlmMessage(LlmRole.ASSISTANT, listOf(LlmBlock.ToolUse(Ids.new(), name, input))), StopReason.TOOL_USE) }
    }

    fun answer(t: String) = synchronized(script) { script.addLast { text(t) } }

    fun fail(e: Exception) = synchronized(script) { script.addLast { throw e } }

    private fun text(t: String) = LlmResponse(LlmMessage(LlmRole.ASSISTANT, listOf(LlmBlock.Text(t))), StopReason.END)
}

class RecordingDispatcher : AgentDispatcher {
    val sent = CopyOnWriteArrayList<Pair<AgentConfig, DispatchPayload>>()
    @Volatile var fail = false

    override suspend fun dispatch(agent: AgentConfig, secret: String, payload: DispatchPayload) {
        if (fail) throw IllegalStateException("endpoint down")
        sent += agent to payload
    }
}

/** Keeps every audit batch in memory. */
class RecordingSink : mayday.audit.ports.secondary.AuditSink {
    override val name = "recording"
    val records = CopyOnWriteArrayList<mayday.audit.domain.model.AuditRecord>()
    val lines = CopyOnWriteArrayList<String>()

    override fun write(batch: mayday.audit.ports.secondary.AuditBatch) {
        records += batch.records
        lines += batch.lines
    }
}

/** A clock that tests move by hand. */
class TestClock(@Volatile var at: Instant = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS)) : java.time.Clock() {
    override fun instant(): Instant = at
    override fun getZone(): java.time.ZoneId = java.time.ZoneOffset.UTC
    override fun withZone(zone: java.time.ZoneId): java.time.Clock = this
    fun advance(d: java.time.Duration) { at = at.plus(d) }
}

/** Records every page that the escalation context sends. */
class RecordingPager : mayday.escalation.Pager {
    val pages = CopyOnWriteArrayList<mayday.escalation.PageNotice>()
    @Volatile var fail = false
    /** Time before the pager answers, like a webhook that times out. */
    @Volatile var delayMs = 0L
    override suspend fun page(notice: mayday.escalation.PageNotice) {
        if (delayMs > 0) kotlinx.coroutines.delay(delayMs)
        if (fail) throw IllegalStateException("Pager endpoint answered HTTP 503")
        pages += notice
    }
}

/** The policy service over [ports], as the Spring context builds it. */
fun policyOf(
    ports: Ports,
    directory: mayday.directory.ports.primary.Directory,
    audit: mayday.audit.ports.primary.AuditTrail = mayday.audit.ports.primary.AuditTrail.none,
    listeners: List<mayday.policy.ports.secondary.OrgSettingListener> = emptyList(),
) = mayday.policy.domain.logic.PolicyService(ports.settings, ports.changeRequests, directory, mayday.shared.domain.logic.TracedEventBus(ports.events, ports.telemetry), ports.clock, audit, listeners)

class Fixture(
    llmEnv: mayday.agents.LlmEnvironment = mayday.agents.LlmEnvironment(),
    extraTools: List<mayday.agents.ToolCatalog> = emptyList(),
    val auditSink: RecordingSink = RecordingSink(),
    val clock: java.time.Clock = java.time.Clock.systemUTC(),
    val pager: RecordingPager = RecordingPager(),
) {
    val llm = FakeLlm()
    val dispatcher = RecordingDispatcher()
    val events = InProcessEventBus()
    val store = MemoryStore(null)
    val directory = mayday.directory.domain.logic.DirectoryService(store.projects, store.teams, clock)
    val audit = mayday.adapters.audit.AuditLog(listOf(auditSink), mayday.audit.domain.model.AuditSettings(), mayday.audit.domain.logic.AuditChain.key("test-secret"), clock)
    val ports = store.ports(events).with(llm = llm, dispatcher = dispatcher, credentials = mayday.adapters.credentials.Credentials(), audit = listOf(auditSink), clock = clock, pager = pager)
    /** Identity reacts to organization settings, as the Spring context wires it. */
    val policy: mayday.policy.domain.logic.PolicyService = policyOf(ports, directory, audit, listOf(object : mayday.policy.ports.secondary.OrgSettingListener {
        override suspend fun orgSettingChanged(key: String) = app.identity.orgSettingChanged(key)
    }))
    val app: App = App(
        AppSettings(secretKey = "test-secret", publicUrl = "http://mayday.test", llm = llmEnv),
        ports,
        directory,
        audit,
        policy,
    ).also { a -> if (extraTools.isNotEmpty()) a.tools = mayday.tools.CompositeCatalog(listOf(a.tools) + extraTools) }
    val project = runBlocking { app.start(); directory.createProject("Payments", "payments") }
    val team = runBlocking { directory.createTeam("Checkout", "checkout", project.id) }
    val other = runBlocking { directory.createTeam("SRE", "sre", null) }

    private fun user(email: String, role: OrgRole, teams: Map<String, TeamRole> = emptyMap(), projectAdmin: Set<String> = emptySet()) =
        User(Ids.new(), email, email.substringBefore('@'), role, teams, projectAdmin, createdAt = Instant.now()).also { runBlocking { store.users.save(it) } }

    val adminUser = user("admin@example.com", OrgRole.ADMIN)
    val teamAdminUser = user("lead@example.com", OrgRole.MEMBER, mapOf(team.id to TeamRole.ADMIN))
    val memberUser = user("member@example.com", OrgRole.MEMBER, mapOf(team.id to TeamRole.MEMBER))
    val viewerUser = user("viewer@example.com", OrgRole.VIEWER)

    val admin: Principal get() = app.identity.principalForUser(adminUser)
    val lead: Principal get() = app.identity.principalForUser(teamAdminUser)
    val member: Principal get() = app.identity.principalForUser(memberUser)
    val viewer: Principal get() = app.identity.principalForUser(viewerUser)

    suspend fun enableLlm() = app.agents.updateLlm(admin, mayday.agents.LlmInput(apiKey = "sk-test", enabled = true))

    suspend fun awaitRun(id: String, timeoutMs: Long = 5000): mayday.agents.AgentRun {
        eventually(timeoutMs, "run $id did not finish") { store.runs.get(id)!!.status.terminal }
        return store.runs.get(id)!!
    }
}
