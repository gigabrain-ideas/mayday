package mayday.identity.domain.model


data class TeamMember(val userId: String, val name: String, val email: String, val role: TeamRole, val managed: Boolean, val disabled: Boolean = false)
