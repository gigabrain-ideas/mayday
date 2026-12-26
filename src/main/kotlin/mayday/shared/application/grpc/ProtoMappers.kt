package mayday.shared.application.grpc

import mayday.alerting.domain.model.Alert
import mayday.alerting.domain.model.AlertStatus
import mayday.api.v1.AlertPage
import mayday.api.v1.DayRow
import mayday.api.v1.Event
import mayday.api.v1.IncidentPage
import mayday.api.v1.IncidentRow
import mayday.api.v1.Postmortem
import mayday.api.v1.TeamRow
import mayday.incidents.domain.model.Incident
import mayday.incidents.domain.model.IncidentStatus
import mayday.incidents.domain.model.Report
import mayday.shared.domain.model.Actor
import mayday.shared.domain.model.ActorKind
import mayday.shared.domain.model.DomainEvent
import mayday.shared.domain.model.Page
import mayday.shared.domain.model.Severity
import mayday.shared.infrastructure.json.toJson
import java.util.UUID
import mayday.api.v1.Actor as ActorProto
import mayday.api.v1.ActorKind as ActorKindProto
import mayday.api.v1.Alert as AlertProto
import mayday.api.v1.AlertStatus as AlertStatusProto
import mayday.api.v1.Incident as IncidentProto
import mayday.api.v1.IncidentStatus as IncidentStatusProto
import mayday.api.v1.Report as ReportProto
import mayday.api.v1.Severity as SeverityProto

/**
 * Direct domain-to-protobuf mappers for the messages on the hot paths: alert and incident lists, alert and incident detail, live events.
 * They call the generated builders and skip the JSON tree of [ProtoJson], which cost most of the CPU under load.
 * `ProtoMappersContractTest` compares each mapper with [ProtoJson] on random values, so a field added to a proto file and not
 * here fails the build. Cold paths keep [ProtoJson].
 */
object ProtoMappers {
    private val severities = Severity.entries.associateWith { SeverityProto.valueOf("SEVERITY_${it.name}") }
    private val actorKinds = ActorKind.entries.associateWith { ActorKindProto.valueOf("ACTOR_KIND_${it.name}") }
    private val alertStatuses = AlertStatus.entries.associateWith { AlertStatusProto.valueOf("ALERT_STATUS_${it.name}") }
    private val incidentStatuses = IncidentStatus.entries.associateWith { IncidentStatusProto.valueOf("INCIDENT_STATUS_${it.name}") }

    private fun ts(i: java.time.Instant) = ProtoJson.timestamp(i)

    fun actor(a: Actor): ActorProto =
        ActorProto
            .newBuilder()
            .setKind(actorKinds.getValue(a.kind))
            .setId(a.ref)
            .setName(a.name)
            .also { b -> a.onBehalfOf?.let { b.setOnBehalfOf(it.toString()) } }
            .build()

    fun alert(a: Alert): AlertProto {
        val b =
            AlertProto
                .newBuilder()
                .setId(a.id.toString())
                .setFingerprint(a.fingerprint)
                .setSource(a.source)
                .setTitle(a.title)
                .setDescription(a.description)
                .setSeverity(severities.getValue(a.severity))
                .setStatus(alertStatuses.getValue(a.status))
                .addAllTeamIds(a.teamIds.map(UUID::toString))
                .putAllLabels(a.labels)
                .setFirstSeenAt(ts(a.firstSeenAt))
                .setLastSeenAt(ts(a.lastSeenAt))
                .setCount(a.count)
                .setVersion(a.version)
                .setWaitsForHuman(a.waitsForHuman)
        a.externalUrl?.let { b.setExternalUrl(it) }
        a.runbookUrl?.let { b.setRunbookUrl(it) }
        a.incidentId?.let { b.setIncidentId(it.toString()) }
        a.acknowledgedBy?.let { b.setAcknowledgedBy(actor(it)) }
        a.resolvedAt?.let { b.setResolvedAt(ts(it)) }
        a.resolvedBy?.let { b.setResolvedBy(actor(it)) }
        a.resolvedUnderRunbook?.let { b.setResolvedUnderRunbook(it.toString()) }
        return b.build()
    }

    fun alertPage(p: Page<Alert>): AlertPage =
        AlertPage
            .newBuilder()
            .also { b ->
                p.items.forEach { b.addItems(alert(it)) }
                p.nextCursor?.let { b.setNextCursor(it) }
            }.build()

    fun incident(i: Incident): IncidentProto {
        val b =
            IncidentProto
                .newBuilder()
                .setId(i.id.toString())
                .setNumber(i.number)
                .setKey(i.key)
                .setTitle(i.title)
                .setDescription(i.description)
                .setSeverity(severities.getValue(i.severity))
                .setStatus(incidentStatuses.getValue(i.status))
                .addAllTeamIds(i.teamIds.map(UUID::toString))
                .setReportedAt(ts(i.reportedAt))
                .setPostmortemRequired(i.postmortemRequired)
                .setResolutionNotes(i.resolutionNotes)
                .addAllAlertIds(i.alertIds.map(UUID::toString))
                .putAllLabels(i.labels)
                .setCreatedBy(actor(i.createdBy))
                .setCreatedAt(ts(i.createdAt))
                .setUpdatedAt(ts(i.updatedAt))
                .setVersion(i.version)
        i.commanderId?.let { b.setCommanderId(it.toString()) }
        i.impactStartedAt?.let { b.setImpactStartedAt(ts(it)) }
        i.impactEndedAt?.let { b.setImpactEndedAt(ts(it)) }
        i.discoveredAt?.let { b.setDiscoveredAt(ts(it)) }
        i.acknowledgedAt?.let { b.setAcknowledgedAt(ts(it)) }
        i.resolvedAt?.let { b.setResolvedAt(ts(it)) }
        i.postmortemDueAt?.let { b.setPostmortemDueAt(ts(it)) }
        // Postmortems are rare and large: the generic converter is good enough for them.
        i.postmortem?.let { b.setPostmortem(it.toJson().into(Postmortem.newBuilder())) }
        return b.build()
    }

    fun incidentPage(p: Page<Incident>): IncidentPage =
        IncidentPage
            .newBuilder()
            .also { b ->
                p.items.forEach { b.addItems(incident(it)) }
                p.nextCursor?.let { b.setNextCursor(it) }
            }.build()

    fun event(e: DomainEvent): Event =
        Event
            .newBuilder()
            .setType(
                e.type,
            ).setSubjectId(
                e.subjectId?.toString().orEmpty(),
            ).setAt(ts(e.at))
            .addAllTeamIds(e.teamIds.map(UUID::toString))
            .putAllData(e.data)
            .putAllItem(e.item)
            .setTraceparent(e.traceparent)
            .build()

    fun report(r: Report): ReportProto {
        val b =
            ReportProto
                .newBuilder()
                .setIncidents(
                    r.incidents,
                ).setOpen(r.open)
                .setResolved(r.resolved)
                .setAlerts(r.alerts)
                .setAlertsWithIncident(r.alertsWithIncident)
                .putAllBySeverity(r.bySeverity.mapKeys { it.key.name })
                .setPostmortemsRequired(
                    r.postmortemsRequired,
                ).setPostmortemsPublished(r.postmortemsPublished)
                .setPostmortemsOverdue(r.postmortemsOverdue)
        r.mttaMinutes?.let { b.setMttaMinutes(it) }
        r.mttrMinutes?.let { b.setMttrMinutes(it) }
        r.mttdMinutes?.let { b.setMttdMinutes(it) }
        for (t in r.byTeam) {
            b.addByTeam(
                TeamRow
                    .newBuilder()
                    .setTeamId(t.teamId.toString())
                    .setTeamName(t.teamName)
                    .setIncidents(t.incidents)
                    .setOpen(t.open)
                    .setAlerts(t.alerts)
                    .also { tb -> t.mttrMinutes?.let { tb.setMttrMinutes(it) } },
            )
        }
        for (d in r.byDay) {
            b.addByDay(
                DayRow
                    .newBuilder()
                    .setDay(d.day.toString())
                    .putAllBySeverity(
                        d.bySeverity.mapKeys {
                            it.key.name
                        },
                    ).setAlerts(d.alerts),
            )
        }
        for (i in r.longest) {
            b.addLongest(
                IncidentRow
                    .newBuilder()
                    .setKey(i.key)
                    .setTitle(i.title)
                    .setSeverity(severities.getValue(i.severity))
                    .setStatus(i.status.name)
                    .addAllTeamIds(i.teamIds.map(UUID::toString))
                    .also { ib -> i.durationMinutes?.let { ib.setDurationMinutes(it) } },
            )
        }
        return b.build()
    }
}
