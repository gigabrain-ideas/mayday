package mayday.organization.domain.secondary

import mayday.organization.domain.model.DirectoryGroup
import java.util.UUID

interface GroupRepository {
    suspend fun get(id: UUID): DirectoryGroup?

    suspend fun list(): List<DirectoryGroup>

    suspend fun save(group: DirectoryGroup)

    suspend fun delete(id: UUID)
}
