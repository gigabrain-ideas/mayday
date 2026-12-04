package mayday.policy.domain.secondary

import mayday.policy.domain.model.ChangeRequest
import mayday.policy.domain.model.ChangeRequestStatus

interface ChangeRequestRepository {
    suspend fun get(id: String): ChangeRequest?

    suspend fun list(status: ChangeRequestStatus?): List<ChangeRequest>

    suspend fun save(request: ChangeRequest)
}
