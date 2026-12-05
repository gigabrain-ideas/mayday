package mayday.alerting.domain.services

import mayday.alerting.domain.model.AlertDefinition
import mayday.alerting.domain.model.AlertDefinitionInput
import mayday.alerting.domain.model.AlertSignal
import mayday.alerting.domain.primary.AlertDefinitions
import mayday.alerting.domain.secondary.AlertDefinitionRepository
import mayday.audit.domain.model.AuditCategory
import mayday.audit.domain.model.AuditTarget
import mayday.audit.domain.primary.AuditTrail
import mayday.audit.domain.services.record
import mayday.organization.domain.model.Principal
import mayday.organization.domain.primary.Organization
import mayday.organization.domain.services.Access
import mayday.organization.domain.services.CanRead
import mayday.organization.domain.services.CanWrite
import mayday.organization.domain.services.audit
import mayday.organization.domain.services.caller
import mayday.shared.domain.model.Conflict
import mayday.shared.domain.model.DomainEvent
import mayday.shared.domain.model.Forbidden
import mayday.shared.domain.model.Ids
import mayday.shared.domain.model.Invalid
import mayday.shared.domain.model.NotFound
import mayday.shared.domain.secondary.EventPublisher
import org.springframework.stereotype.Service
import java.time.Clock
import java.util.UUID

private const val MAX_LABELS = 20

@Service
class AlertDefinitionService(
    private val definitions: AlertDefinitionRepository,
    private val directory: Organization,
    private val events: EventPublisher,
    private val clock: Clock,
    private val audit: AuditTrail,
) : AlertDefinitions {
    @CanRead
    override suspend fun list(teamId: UUID?): List<AlertDefinition> {
        val all = definitions.list()
        if (teamId == null) return all
        val team = directory.team(teamId).id
        return all.filter { team in it.teamIds }
    }

    @CanRead
    override suspend fun get(id: UUID) = definitions.get(id) ?: throw NotFound("Alert definition")

    @CanWrite
    override suspend fun create(input: AlertDefinitionInput): AlertDefinition {
        val by = caller()
        val now = clock.instant()
        val d =
            validated(
                AlertDefinition(
                    Ids.new(),
                    input.name.trim(),
                    teams(by, input.teamIds),
                    input.source.trim(),
                    input.labels.trimmed(),
                    input.groupBy.map { it.trim() }.distinct(),
                    now,
                    now,
                ),
            )
        definitions.save(d, null)
        changed("alert_definition.created", by, d)
        return d
    }

    @CanWrite
    override suspend fun update(
        id: UUID,
        input: AlertDefinitionInput,
        expectedVersion: Long?,
    ): AlertDefinition {
        val by = caller()
        val cur = get(id)
        requireLeads(by, cur.teamIds)
        if (expectedVersion != null && expectedVersion != cur.version) throw Conflict("The alert definition changed. Reload and try again.")
        val next =
            validated(
                cur.copy(
                    name = input.name.trim(),
                    teamIds = teams(by, input.teamIds.ifEmpty { cur.teamIds }),
                    source = input.source.trim(),
                    labels = input.labels.trimmed(),
                    groupBy = input.groupBy.map { it.trim() }.distinct(),
                    updatedAt = clock.instant(),
                    version =
                        cur.version + 1,
                ),
            )
        definitions.save(next, cur.version)
        changed("alert_definition.updated", by, next)
        return next
    }

    @CanWrite
    override suspend fun delete(id: UUID) {
        val by = caller()
        val cur = get(id)
        requireLeads(by, cur.teamIds)
        definitions.delete(id)
        changed("alert_definition.deleted", by, cur)
    }

    override suspend fun matchFor(signal: AlertSignal): AlertDefinition? =
        definitions
            .list()
            .filter { it.matches(signal) }
            .minWithOrNull(compareByDescending<AlertDefinition> { it.criteria }.thenBy { it.createdAt }.thenBy { it.id })

    private suspend fun teams(
        by: Principal,
        refs: List<UUID>,
    ): List<UUID> {
        val teamIds = refs.ifEmpty { throw Invalid("A team is required") }.map { directory.team(it).id }.distinct()
        requireLeads(by, teamIds)
        return teamIds
    }

    private suspend fun requireLeads(
        by: Principal,
        teamIds: List<UUID>,
    ) {
        if (!teamIds.all {
                Access.isTeamAdmin(by, it, directory.teamOrNull(it)?.projectId)
            }
        ) {
            throw Forbidden("Only the team leads of each team change an alert definition")
        }
    }

    private fun Map<String, String>.trimmed() = mapKeys { it.key.trim() }.mapValues { it.value.trim() }

    private fun validated(d: AlertDefinition): AlertDefinition {
        if (d.name.isBlank()) throw Invalid("Name is required")
        if (d.criteria == 0) throw Invalid("Name the signals: a source or labels")
        if (d.labels.keys.any { it.isBlank() } || d.groupBy.any { it.isBlank() }) throw Invalid("A label needs a name")
        if (d.labels.size > MAX_LABELS || d.groupBy.size > MAX_LABELS) throw Invalid("At most $MAX_LABELS labels")
        return d
    }

    private suspend fun changed(
        type: String,
        by: Principal,
        d: AlertDefinition,
    ) {
        audit.record(
            AuditCategory.ALERT,
            type,
            by.audit(),
            AuditTarget("alert_definition", d.id, d.name),
            mapOf(
                "teams" to d.teamIds.joinToString(","),
                "source" to d.source,
                "group_by" to d.groupBy.joinToString(","),
                "version" to d.version.toString(),
            ),
            d.teamIds,
        )
        events.publish(DomainEvent(type, d.id, clock.instant(), d.teamIds))
    }
}
