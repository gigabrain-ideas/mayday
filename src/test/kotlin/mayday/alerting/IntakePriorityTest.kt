package mayday.alerting

import kotlin.test.Test
import kotlin.test.assertTrue
import mayday.AppSettings
import mayday.Ports
import mayday.TestApp
import mayday.identity.OrgRole
import mayday.ports
import mayday.shared.domain.model.Severity
import mayday.suspendTest

/** Alert intake runs as critical work, so storage keeps connections for it when reads saturate the pool. */
class IntakePriorityTest {
    @Test
    fun `alert intake writes run as critical work`() = suspendTest {
        val store = mayday.adapters.memory.MemoryStore(null)
        val seen = java.util.concurrent.CopyOnWriteArrayList<Boolean>()
        val alerts = object : mayday.alerting.AlertRepository by store.alerts {
            override suspend fun save(alert: mayday.alerting.Alert, expectedVersion: Long?) {
                seen += kotlin.coroutines.coroutineContext[mayday.shared.domain.model.CriticalWork.Key] != null
                store.alerts.save(alert, expectedVersion)
            }
        }
        val b = store.ports()
        val directory = mayday.directory.domain.logic.DirectoryService(b.projects, b.teams, b.clock)
        val app = Ports(
            b.projects, b.teams, b.users, b.tokens, b.settings, b.changeRequests, b.incidents, b.timeline, alerts,
            b.agents, b.runs, b.mcpServers, b.config, b.schedules, b.overrides, b.escalationPolicies, b.escalations, b.groups, b.runbooks, b.events,
        ).let { TestApp(AppSettings(secretKey = "test-secret"), it) }
        app.start()
        directory.createTeam("Checkout", "checkout", null)
        val admin = mayday.identity.User(mayday.shared.domain.model.Ids.new(), "admin@example.com", "admin", mayday.identity.OrgRole.ADMIN, emptyMap(), createdAt = java.time.Instant.now())
        store.users.save(admin)
        app.alerts.ingest(app.identity.principalForUser(admin), AlertSignal("Disk full", Severity.SEV4, "checkout"))
        assertTrue(seen.isNotEmpty() && seen.all { it }, "saves outside critical work: $seen")
    }
}
