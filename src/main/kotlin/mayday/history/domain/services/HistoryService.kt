package mayday.history.domain.services

import mayday.alerting.domain.primary.AlertQueries
import mayday.audit.domain.model.AuditActor
import mayday.audit.domain.model.AuditCategory
import mayday.audit.domain.model.AuditParty
import mayday.audit.domain.model.AuditTarget
import mayday.audit.domain.primary.AuditTrail
import mayday.audit.domain.services.record
import mayday.history.domain.model.ActivityEntry
import mayday.history.domain.model.ActivityKind
import mayday.history.domain.model.Subject
import mayday.history.domain.model.SubjectType
import mayday.history.domain.primary.ActivityLog
import mayday.history.domain.primary.History
import mayday.history.domain.secondary.ActivityRepository
import mayday.incidents.domain.primary.IncidentQueries
import mayday.organization.domain.services.CanRead
import mayday.organization.domain.services.CanWrite
import mayday.organization.domain.services.audit
import mayday.organization.domain.services.caller
import mayday.organization.domain.services.callerOrNull
import mayday.shared.domain.model.Actor
import mayday.shared.domain.model.ActorKind
import mayday.shared.domain.model.DomainEvent
import mayday.shared.domain.model.Ids
import mayday.shared.domain.model.Invalid
import mayday.shared.domain.secondary.EventPublisher
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Instant
import java.util.UUID

@Service
class HistoryService(
    private val activity: ActivityRepository,
    private val alerts: AlertQueries,
    private val incidents: IncidentQueries,
    private val audit: AuditTrail,
    private val events: EventPublisher,
    private val clock: Clock,
) : History,
    ActivityLog {
    @CanRead
    override suspend fun list(subject: Subject): List<ActivityEntry> = activity.list(resolve(subject).first)

    @CanWrite
    override suspend fun report(
        subject: Subject,
        kind: ActivityKind,
        text: String,
        data: Map<String, String>,
        at: Instant?,
    ): ActivityEntry {
        if (!kind.reported) throw Invalid("Mayday records $kind itself. Report one of ${ActivityKind.REPORTED.joinToString()}.")
        val (s, teams) = resolve(subject)
        val e = appendWritten(s, kind, caller().actor, text, data, teams, at)
        events.publish(
            DomainEvent(
                if (s.type ==
                    SubjectType.INCIDENT
                ) {
                    "incident.timeline"
                } else {
                    "alert.history"
                },
                s.id,
                e.at,
                teams,
                emptyMap(),
            ),
        )
        return e
    }

    override suspend fun appendWritten(
        subject: Subject,
        kind: ActivityKind,
        actor: Actor,
        text: String,
        data: Map<String, String>,
        teams: List<UUID>,
        at: Instant?,
    ): ActivityEntry {
        if (text.isBlank()) throw Invalid("Text is required")
        if (text.length + data.entries.sumOf { it.key.length + it.value.length } > MAX_CHARS) {
            throw Invalid("The entry is longer than $MAX_CHARS characters")
        }
        return append(subject, kind, actor, text.trim(), data, teams, at?.takeIf { !it.isAfter(clock.instant()) })
    }

    override suspend fun append(
        subject: Subject,
        kind: ActivityKind,
        actor: Actor,
        text: String,
        data: Map<String, String>,
        teams: List<UUID>,
        at: Instant?,
    ): ActivityEntry {
        val entry = ActivityEntry(Ids.new(), subject, at ?: clock.instant(), kind, actor, text, data)
        activity.append(entry)
        val category = if (subject.type == SubjectType.ALERT) AuditCategory.ALERT else AuditCategory.INCIDENT
        audit.record(
            category,
            "${subject.type.name.lowercase()}.${kind.name.lowercase()}",
            auditActor(actor),
            AuditTarget(subject.type.name.lowercase(), subject.id),
            data + ("text" to text.take(500)),
            teams,
        )
        return entry
    }

    /** The subject with its stored id (an incident ref can be a key or a number) and its teams. */
    private suspend fun resolve(subject: Subject): Pair<Subject, List<UUID>> =
        when (subject.type) {
            SubjectType.ALERT -> alerts.get(subject.id).let { subject.copy(id = it.id) to it.teamIds }
            SubjectType.INCIDENT -> incidents.get(subject.id).let { subject.copy(id = it.id) to it.teamIds }
        }

    private fun auditActor(actor: Actor): AuditActor =
        callerOrNull()?.takeIf { it.actor.ref == actor.ref }?.audit() ?: AuditActor(
            actor =
                when (actor.kind) {
                    ActorKind.USER -> AuditParty("user", actor.ref, actor.name)
                    ActorKind.AGENT -> AuditParty("agent", actor.ref, actor.name)
                    ActorKind.SYSTEM -> AuditParty.system
                    ActorKind.INTEGRATION -> AuditParty("integration", actor.ref, actor.name)
                },
            onBehalfOf = actor.onBehalfOf?.let { AuditParty("user", it) },
        )

    companion object {
        const val MAX_CHARS = 20_000
    }
}
