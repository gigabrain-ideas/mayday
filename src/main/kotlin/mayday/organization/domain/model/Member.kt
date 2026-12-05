package mayday.organization.domain.model

import mayday.shared.domain.model.Actor
import mayday.shared.domain.model.ActorKind
import java.util.UUID

/**
 * A member of a team: a person or an agent. The subclass is the role in the team.
 * [managed] is true when identity provider groups own the membership. [actor] names the person or the agent.
 */
abstract class Member {
    abstract val teamId: UUID
    abstract val actor: Actor
    abstract val email: String
    abstract val managed: Boolean
    abstract val disabled: Boolean
    abstract val role: TeamRole

    val isAgent: Boolean get() = actor.kind == ActorKind.AGENT

    /** True when the member manages the team: its members, its settings and its schedules. */
    open val manages: Boolean get() = false

    companion object {
        fun of(
            role: TeamRole,
            teamId: UUID,
            actor: Actor,
            email: String = "",
            managed: Boolean = false,
            disabled: Boolean = false,
        ): Member =
            when (role) {
                TeamRole.MEMBER -> Responder(teamId, actor, email, managed, disabled)
                TeamRole.ADMIN -> TeamLead(teamId, actor, email, managed, disabled)
            }
    }
}

/** Responds to the alerts and incidents of the team and covers schedule periods. */
data class Responder(
    override val teamId: UUID,
    override val actor: Actor,
    override val email: String = "",
    override val managed: Boolean = false,
    override val disabled: Boolean = false,
) : Member() {
    override val role: TeamRole get() = TeamRole.MEMBER
}

/** The team lead is the team admin. Otherwise the lead has the rights of a responder. */
data class TeamLead(
    override val teamId: UUID,
    override val actor: Actor,
    override val email: String = "",
    override val managed: Boolean = false,
    override val disabled: Boolean = false,
) : Member() {
    override val role: TeamRole get() = TeamRole.ADMIN
    override val manages: Boolean get() = true
}
