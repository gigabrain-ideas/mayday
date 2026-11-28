package mayday.identity

import mayday.shared.Clock
import java.time.Duration
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap

/**
 * Every authenticated call reads its user (and its token): two store reads per request. These decorators keep the rows for at most
 * [CACHE_TTL]. They cache rows only, never a principal or a refusal: the disabled check, scopes and expiry run on every call.
 * A write through the same decorator clears its entry at once; a write elsewhere (another replica, SCIM, group sync) shows after
 * at most [CACHE_TTL]. That bounds a revocation to 5 seconds.
 */
val CACHE_TTL: Duration = Duration.ofSeconds(5)
private const val MAX_ENTRIES = 100_000

private class Entry<T>(val value: T?, val readAt: Instant)

private class TtlCache<T>(private val clock: Clock) {
    private val map = ConcurrentHashMap<String, Entry<T>>()

    suspend fun get(key: String, load: suspend () -> T?): T? {
        val now = clock.now()
        map[key]?.takeIf { it.readAt.plus(CACHE_TTL).isAfter(now) }?.let { return it.value }
        val v = load()
        if (map.size >= MAX_ENTRIES) map.clear()
        map[key] = Entry(v, now)
        return v
    }

    fun remove(key: String) { map.remove(key) }
    fun clear() = map.clear()
}

class CachedUsers(private val inner: UserRepository, clock: Clock) : UserRepository by inner {
    private val byId = TtlCache<User>(clock)

    override suspend fun get(id: String): User? = byId.get(id) { inner.get(id) }

    override suspend fun save(user: User) {
        inner.save(user)
        byId.remove(user.id)
    }
}

class CachedTokens(private val inner: TokenRepository, clock: Clock) : TokenRepository by inner {
    private val byHash = TtlCache<ApiToken>(clock)

    override suspend fun byHash(hash: String): ApiToken? = byHash.get(hash) { inner.byHash(hash) }

    override suspend fun save(token: ApiToken) {
        inner.save(token)
        byHash.clear()
    }

    override suspend fun delete(id: String) {
        inner.delete(id)
        byHash.clear()
    }
}
