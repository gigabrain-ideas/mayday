package mayday.policy.domain.logic

import java.time.Clock
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import mayday.infrastructure.inmemory.TestClock
import mayday.infrastructure.memory.InProcessEventBus
import mayday.infrastructure.memory.MemoryStore
import mayday.policy.domain.model.Keys
import mayday.policy.domain.model.ORG_ID
import mayday.policy.domain.model.Scope
import mayday.policy.domain.model.SettingValue
import mayday.policy.ports.secondary.SettingRepository
import mayday.shared.domain.model.Actor
import mayday.suspendTest

/** Every replica caches the policy. A change on another replica must win over a read that was in flight when the change arrived. */
class PolicyCacheTest {
    private val store = MemoryStore(null)

    /** The first read takes its snapshot, then waits, like a slow database query. */
    private inner class SlowFirstRead : SettingRepository by store.settings {
        val reading = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        @Volatile private var first = true
        override suspend fun all(): List<SettingValue> {
            val snapshot = store.settings.all()
            if (first) { first = false; reading.complete(Unit); release.await() }
            return snapshot
        }
    }

    @Test
    fun `a change that arrives during a read is not lost`() = suspendTest {
        val repo = SlowFirstRead()
        val bus = InProcessEventBus()
        val policy = PolicyService(repo, store.changeRequests, mayday.directory.domain.logic.DirectoryService(store.projects, store.teams, Clock.systemUTC()), bus, Clock.systemUTC(), mayday.audit.ports.primary.AuditTrail.none, emptyList())
        val read = async(Dispatchers.IO) { policy.bool(Keys.AGENT_AUTO_REMEDIATION, emptyList()) }
        repo.reading.await()
        store.settings.save(SettingValue(Scope.ORG, ORG_ID, Keys.AGENT_AUTO_REMEDIATION, "true", updatedBy = Actor.system, updatedAt = Instant.now()))
        bus.publish(mayday.shared.domain.model.DomainEvent(PolicyService.SETTING_CHANGED, "another-replica", Instant.now()))
        repo.release.complete(Unit)
        read.await()
        assertEquals(true, policy.bool(Keys.AGENT_AUTO_REMEDIATION, emptyList()), "the change on another replica wins")
    }

    @Test
    fun `a change whose event was lost is enforced after the cache time to live`() = suspendTest {
        val clock = TestClock()
        val policy = PolicyService(store.settings, store.changeRequests, mayday.directory.domain.logic.DirectoryService(store.projects, store.teams, clock), InProcessEventBus(), clock, mayday.audit.ports.primary.AuditTrail.none, emptyList())
        assertEquals(false, policy.bool(Keys.AGENT_AUTO_REMEDIATION, emptyList()))
        store.settings.save(SettingValue(Scope.ORG, ORG_ID, Keys.AGENT_AUTO_REMEDIATION, "true", updatedBy = Actor.system, updatedAt = Instant.now()))
        assertEquals(false, policy.bool(Keys.AGENT_AUTO_REMEDIATION, emptyList()), "cached: the setting.changed event did not arrive")
        clock.at = clock.at.plus(PolicyService.CACHE_TTL).plusSeconds(1)
        assertEquals(true, policy.bool(Keys.AGENT_AUTO_REMEDIATION, emptyList()), "the time to live bounds a stale policy")
    }
}
