package mayday.organization.domain.services

import mayday.organization.domain.model.OrgRole
import mayday.organization.domain.model.Principal
import mayday.organization.domain.model.Team
import mayday.organization.domain.model.TeamRole
import mayday.organization.domain.model.TokenScope
import mayday.shared.domain.model.Forbidden
import java.util.UUID

object Access {
    fun requireRead(p: Principal) {
        if (!p.has(TokenScope.READ)) throw Forbidden("The token does not allow read access")
    }

    fun canWrite(p: Principal) = p.has(TokenScope.READ) && p.has(TokenScope.WRITE) && p.role.rank >= OrgRole.MEMBER.rank

    fun requireWrite(p: Principal) {
        if (canWrite(p)) return
        requireRead(p)
        if (!p.has(TokenScope.WRITE)) throw Forbidden("The token does not allow write access")
        throw Forbidden("Viewers cannot change data")
    }

    fun isAdmin(p: Principal) = p.has(TokenScope.ADMIN) && p.role == OrgRole.ADMIN

    fun requireAdmin(p: Principal) {
        if (!isAdmin(p)) throw Forbidden("This action requires an administrator")
    }

    /** The team lead, a project admin of the team's project, or an organization admin. */
    fun isTeamAdmin(
        p: Principal,
        teamId: UUID,
        projectId: UUID?,
    ): Boolean {
        if (isAdmin(p)) return true
        if (!p.has(TokenScope.WRITE)) return false
        if (p.teams[teamId] == TeamRole.ADMIN) return true
        return projectId != null && p.user?.let { projectId in it.projectAdmin } == true
    }

    /** A team admin who can write: changes the schedules and the escalation policies of the team. */
    fun managesOnCall(
        p: Principal,
        team: Team,
    ) = canWrite(p) && isTeamAdmin(p, team.id, team.projectId)

    fun isProjectAdmin(
        p: Principal,
        projectId: UUID,
    ): Boolean {
        if (isAdmin(p)) return true
        if (!p.has(TokenScope.WRITE)) return false
        return p.user?.let { projectId in it.projectAdmin } ?: false
    }
}
