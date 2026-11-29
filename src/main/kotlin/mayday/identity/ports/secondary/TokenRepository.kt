package mayday.identity.ports.secondary

import org.springframework.cache.annotation.CacheEvict
import org.springframework.cache.annotation.Cacheable
import mayday.identity.domain.model.ApiToken
import mayday.identity.domain.model.OwnerKind

const val TOKENS_CACHE = "tokens"

/** Every token call reads its token: [TOKENS_CACHE] keeps a row for a few seconds, and a write here evicts them all. */
interface TokenRepository {
    @Cacheable(TOKENS_CACHE, key = "#hash", sync = true)
    suspend fun byHash(hash: String): ApiToken?
    suspend fun byOwner(kind: OwnerKind, ownerId: String): List<ApiToken>
    suspend fun get(id: String): ApiToken?
    @CacheEvict(TOKENS_CACHE, allEntries = true)
    suspend fun save(token: ApiToken)

    @CacheEvict(TOKENS_CACHE, allEntries = true)
    suspend fun delete(id: String)
}
