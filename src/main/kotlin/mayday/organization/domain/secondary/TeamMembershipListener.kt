package mayday.organization.domain.secondary

import java.util.UUID

/** Told when a person leaves a team, so other contexts (on-call rotations) can follow. */
interface TeamMembershipListener {
    suspend fun membershipRemoved(
        teamId: UUID,
        userId: UUID,
    )
}
