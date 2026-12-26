package mayday.policy.domain.secondary

import mayday.policy.domain.model.ChangeRequest
import mayday.policy.domain.model.ChangeRequestStatus
import java.util.UUID

interface ChangeRequestRepository {
    suspend fun get(id: UUID): ChangeRequest?

    /** In creation order. */
    suspend fun list(status: ChangeRequestStatus?): List<ChangeRequest>

    suspend fun save(request: ChangeRequest)
}
