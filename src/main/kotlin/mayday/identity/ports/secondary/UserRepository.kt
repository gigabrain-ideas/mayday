package mayday.identity.ports.secondary

import org.springframework.cache.annotation.CacheEvict
import org.springframework.cache.annotation.Cacheable
import mayday.shared.domain.model.Page
import mayday.identity.domain.model.User

const val USERS_CACHE = "users"

/** Every authenticated call reads its user: [USERS_CACHE] keeps a row for a few seconds, and a save here evicts it. */
interface UserRepository {
    @Cacheable(USERS_CACHE, key = "#id", sync = true)
    suspend fun get(id: String): User?
    suspend fun byEmail(email: String): User?
    suspend fun byExternalId(externalId: String): User?
    suspend fun list(query: String?, cursor: String?, limit: Int): Page<User>
    suspend fun byIds(ids: Collection<String>): List<User>
    suspend fun count(): Long
    @CacheEvict(USERS_CACHE, key = "#user.id")
    suspend fun save(user: User)
    suspend fun withAgentAdmin(): List<User>
    suspend fun byTeam(teamId: String): List<User>

    /** Users with at least one of [keys] in [User.idpGroups] or [User.scimGroups]. */
    suspend fun withGroups(keys: Set<String>): List<User>
    suspend fun byScimExternalId(externalId: String): User?
}
