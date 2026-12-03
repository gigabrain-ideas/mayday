package mayday.identity.domain.secondary

import mayday.identity.domain.model.DirectoryGroup

interface GroupRepository {
    suspend fun get(id: String): DirectoryGroup?
    suspend fun list(): List<DirectoryGroup>
    suspend fun save(group: DirectoryGroup)
    suspend fun delete(id: String)
}
