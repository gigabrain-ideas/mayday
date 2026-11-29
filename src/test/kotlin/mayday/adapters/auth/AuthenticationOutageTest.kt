package mayday.adapters.auth

import kotlin.test.Test
import kotlin.test.assertFailsWith
import mayday.AppSettings
import mayday.Ports
import mayday.TestApp
import mayday.ports
import mayday.shared.domain.model.Unauthenticated
import mayday.suspendTest

/**
 * A database outage during sign-in is "try again", never "signed out": browsers stop retrying on unauthenticated.
 * (A user read in the last 5 seconds comes from the identity cache and still signs in.)
 */
class AuthenticationOutageTest {
    private val store = mayday.adapters.memory.MemoryStore(null)
    private val base = store.ports()
    @Volatile private var down = false
    private val users = object : mayday.identity.UserRepository by store.users {
        override suspend fun get(id: String): mayday.identity.User? = if (down) throw mayday.shared.domain.model.Unavailable("The database is busy. Try again.") else store.users.get(id)
    }
    private val app = Ports(
        base.projects, base.teams, users, base.tokens, base.settings, base.changeRequests, base.incidents, base.timeline, base.alerts,
        base.agents, base.runs, base.mcpServers, base.config, base.schedules, base.overrides, base.escalationPolicies, base.escalations,
        base.groups, base.runbooks, base.events,
    ).let { TestApp(AppSettings(), it) }
    private val sessions = mayday.adapters.auth.Sessions(app.signer, java.time.Duration.ofHours(1), false)
    private val auth = mayday.adapters.auth.Authenticator(app.identity, null, sessions, false, "http://localhost")

    @Test
    fun `a session whose user cannot be read because the database is down is unavailable`() = suspendTest {
        val user = app.identity.upsertSso("sub-1", "ana@example.com", "Ana", null, true)
        val cookie = "${mayday.adapters.auth.Sessions.COOKIE}=${sessions.issue(user.id)}"
        down = true
        assertFailsWith<mayday.shared.domain.model.Unavailable> { auth.principal(null, cookie) }
    }

    @Test
    fun `a session of a user that no longer exists is unauthenticated`() = suspendTest {
        val cookie = "${mayday.adapters.auth.Sessions.COOKIE}=${sessions.issue("no-such-user")}"
        assertFailsWith<Unauthenticated> { auth.principal(null, cookie) }
    }
}
