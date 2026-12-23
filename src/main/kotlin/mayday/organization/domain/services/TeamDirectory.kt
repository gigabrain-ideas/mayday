package mayday.organization.domain.services

import mayday.organization.domain.model.Team
import mayday.organization.domain.model.alertLabelOf
import mayday.organization.domain.model.validAlertLabel
import mayday.organization.domain.primary.Organization
import mayday.organization.domain.secondary.TeamRepository
import mayday.shared.domain.model.Conflict
import mayday.shared.domain.model.Ids
import mayday.shared.domain.model.Invalid
import org.springframework.stereotype.Component
import java.time.Clock
import java.util.UUID

/**
 * Team changes with no access check, for this context only: sign-in changes teams before a caller exists, and SCIM with a token that has only
 * the SCIM scope. Everyone else uses the port OrganizationAdmin.
 */
@Component
class TeamDirectory(
    private val directory: Organization,
    private val teams: TeamRepository,
    private val clock: Clock,
) {
    suspend fun teamsWithGroups() = teams.list().filter { it.groups.isNotEmpty() }

    /** A free alert label made from [name]: "payments", then "payments-2", "payments-3" and so on. */
    suspend fun freeAlertLabel(name: String): String {
        val base = alertLabelOf(name).take(58)
        if (teams.byAlertLabel(base) == null) return base
        return (2..10_000).asSequence().map { "$base-$it" }.first { teams.byAlertLabel(it) == null }
    }

    suspend fun createTeam(
        name: String,
        alertLabel: String?,
        projectId: UUID?,
        description: String,
        memberGroups: Set<String> = emptySet(),
        ownerGroups: Set<String> = emptySet(),
    ): Team {
        val s = validAlertLabel(alertLabel ?: alertLabelOf(name))
        if (teams.byAlertLabel(s) != null) throw Conflict("The alert label '$s' belongs to another team")
        if (name.isBlank()) throw Invalid("Name is required")
        val pid = projectId?.let { directory.project(it).id }
        return Team(
            Ids.new(),
            s,
            name.trim(),
            pid,
            description,
            clock.instant(),
            clean(memberGroups),
            clean(ownerGroups),
        ).also { teams.save(it) }
    }

    suspend fun renameTeam(
        id: UUID,
        name: String,
    ) = directory.team(id).copy(name = name.trim()).also { teams.save(it) }

    suspend fun setTeamGroups(
        id: UUID,
        memberGroups: Set<String>,
        ownerGroups: Set<String>,
    ) = directory.team(id).copy(memberGroups = clean(memberGroups), ownerGroups = clean(ownerGroups)).also { teams.save(it) }

    private fun clean(groups: Set<String>) = groups.map { it.trim() }.filter { it.isNotEmpty() }.toSet()
}
