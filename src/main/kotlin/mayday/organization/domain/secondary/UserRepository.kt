package mayday.organization.domain.secondary

import mayday.organization.domain.model.User
import mayday.shared.domain.model.Page
import org.springframework.cache.annotation.CacheEvict
import org.springframework.cache.annotation.Cacheable
import org.springframework.cache.annotation.Caching
import java.util.UUID

const val USERS_CACHE = "users"
const val SIGN_INS_CACHE = "sign-ins"

/**
 * Every authenticated call reads its user: [USERS_CACHE] (by id) and [SIGN_INS_CACHE] (by external id) keep a row for a few seconds,
 * and a save here evicts it.
 */
interface UserRepository {
    @Cacheable(USERS_CACHE, key = "#id", sync = true)
    suspend fun get(id: UUID): User?

    suspend fun byEmail(email: String): User?

    @Cacheable(SIGN_INS_CACHE, key = "#externalId", sync = true)
    suspend fun byExternalId(externalId: String): User?

    suspend fun list(
        query: String?,
        cursor: String?,
        limit: Int,
    ): Page<User>

    suspend fun byIds(ids: Collection<UUID>): List<User>

    suspend fun count(): Long

    /** A [User.email], a [User.externalId] or a [User.scimExternalId] that another user has is a Conflict, and nothing changes. */
    @Caching(evict = [CacheEvict(USERS_CACHE, key = "#user.id"), CacheEvict(SIGN_INS_CACHE, allEntries = true)])
    suspend fun save(user: User)

    suspend fun withAgentAdmin(): List<User>

    suspend fun byTeam(teamId: UUID): List<User>

    /** Users with at least one of [keys] in [User.idpGroups] or [User.scimGroups]. */
    suspend fun withGroups(keys: Set<String>): List<User>

    suspend fun byScimExternalId(externalId: String): User?
}
