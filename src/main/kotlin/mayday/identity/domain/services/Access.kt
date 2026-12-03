package mayday.identity.domain.services

import mayday.identity.domain.model.OrgRole
import mayday.identity.domain.model.Principal
import mayday.identity.domain.model.TeamRole
import mayday.identity.domain.model.TokenScope
import mayday.shared.domain.model.Forbidden

object Access {
    fun requireRead(p: Principal) {
        if (!p.has(TokenScope.READ)) throw Forbidden("The token does not allow read access")
    }

    fun requireWrite(p: Principal) {
        requireRead(p)
        if (!p.has(TokenScope.WRITE)) throw Forbidden("The token does not allow write access")
        if (p.role.rank < OrgRole.MEMBER.rank) throw Forbidden("Viewers cannot change data")
    }

    fun isAdmin(p: Principal) = p.has(TokenScope.ADMIN) && p.role == OrgRole.ADMIN

    fun requireAdmin(p: Principal) {
        if (!isAdmin(p)) throw Forbidden("This action requires an administrator")
    }

    fun isTeamAdmin(p: Principal, teamId: String, projectId: String?): Boolean {
        if (isAdmin(p)) return true
        if (!p.has(TokenScope.WRITE)) return false
        val u = p.user ?: return false
        return u.teams[teamId] == TeamRole.ADMIN || (projectId != null && projectId in u.projectAdmin)
    }

    fun isProjectAdmin(p: Principal, projectId: String): Boolean {
        if (isAdmin(p)) return true
        if (!p.has(TokenScope.WRITE)) return false
        return p.user?.let { projectId in it.projectAdmin } ?: false
    }
}
