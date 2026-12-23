package mayday.organization.domain.primary

import mayday.organization.domain.model.Project
import mayday.organization.domain.model.Team
import java.util.UUID

/** Projects and the teams in them. Teams own alerts, incidents, schedules and runbooks. */
interface Organization {
    suspend fun projects(): List<Project>

    suspend fun teams(): List<Team>

    suspend fun project(id: UUID): Project

    suspend fun team(id: UUID): Team

    suspend fun teamOrNull(id: UUID): Team?

    /** The team whose alert label is [label]. Alert intake uses it to find the team of an alert. */
    suspend fun teamByAlertLabel(label: String): Team
}
