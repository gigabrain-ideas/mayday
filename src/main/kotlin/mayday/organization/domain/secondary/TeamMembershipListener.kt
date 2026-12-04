package mayday.organization.domain.secondary

/** Told when a person leaves a team, so other contexts (on-call rotations) can follow. */
interface TeamMembershipListener {
    suspend fun membershipRemoved(
        teamId: String,
        userId: String,
    )
}
