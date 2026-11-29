package mayday.adapters.grpc

import mayday.api.v1.AlertPage
import mayday.api.v1.Event
import mayday.api.v1.IncidentPage
import mayday.shared.domain.model.DomainEvent
import mayday.shared.domain.model.Page

/**
 * Direct domain-to-protobuf mappers for the messages on the hot paths: alert and incident lists, alert and incident detail, live events.
 * They call the generated builders and skip the JSON tree of [ProtoJson], which cost most of the CPU under load.
 * `ProtoMappersContractTest` compares each mapper with [ProtoJson] on random values, so a field added to a proto file and not
 * here fails the build. Cold paths keep [ProtoJson].
 */
object ProtoMappers {
    private val severities = mayday.shared.domain.model.Severity.entries.associateWith { mayday.api.v1.Severity.valueOf("SEVERITY_${it.name}") }
    private val actorKinds = mayday.shared.domain.model.ActorKind.entries.associateWith { mayday.api.v1.ActorKind.valueOf("ACTOR_KIND_${it.name}") }
    private val alertStatuses = mayday.alerting.domain.model.AlertStatus.entries.associateWith { mayday.api.v1.AlertStatus.valueOf("ALERT_STATUS_${it.name}") }
    private val incidentStatuses = mayday.incidents.domain.model.IncidentStatus.entries.associateWith { mayday.api.v1.IncidentStatus.valueOf("INCIDENT_STATUS_${it.name}") }

    private fun ts(i: java.time.Instant) = ProtoJson.timestamp(i)

    fun actor(a: mayday.shared.domain.model.Actor): mayday.api.v1.Actor = mayday.api.v1.Actor.newBuilder()
        .setKind(actorKinds.getValue(a.kind)).setId(a.id).setName(a.name)
        .also { b -> a.onBehalfOf?.let { b.setOnBehalfOf(it) } }
        .build()

    fun alert(a: mayday.alerting.domain.model.Alert): mayday.api.v1.Alert {
        val b = mayday.api.v1.Alert.newBuilder()
            .setId(a.id).setFingerprint(a.fingerprint).setSource(a.source).setTitle(a.title).setDescription(a.description)
            .setSeverity(severities.getValue(a.severity)).setStatus(alertStatuses.getValue(a.status)).setTeamId(a.teamId)
            .putAllLabels(a.labels)
            .setFirstSeenAt(ts(a.firstSeenAt)).setLastSeenAt(ts(a.lastSeenAt)).setCount(a.count).setVersion(a.version)
        a.externalUrl?.let { b.setExternalUrl(it) }
        a.incidentId?.let { b.setIncidentId(it) }
        a.acknowledgedBy?.let { b.setAcknowledgedBy(actor(it)) }
        a.resolvedAt?.let { b.setResolvedAt(ts(it)) }
        a.resolvedBy?.let { b.setResolvedBy(actor(it)) }
        a.resolvedUnderRunbook?.let { b.setResolvedUnderRunbook(it) }
        for (u in a.updates) b.addUpdates(mayday.api.v1.AlertUpdate.newBuilder().setAt(ts(u.at)).setActor(actor(u.actor)).setText(u.text))
        return b.build()
    }

    fun alertPage(p: Page<mayday.alerting.domain.model.Alert>): AlertPage = AlertPage.newBuilder()
        .also { b -> p.items.forEach { b.addItems(alert(it)) }; p.nextCursor?.let { b.setNextCursor(it) } }
        .build()

    fun incident(i: mayday.incidents.domain.model.Incident): mayday.api.v1.Incident {
        val b = mayday.api.v1.Incident.newBuilder()
            .setId(i.id).setNumber(i.number).setKey(i.key).setTitle(i.title).setDescription(i.description)
            .setSeverity(severities.getValue(i.severity)).setStatus(incidentStatuses.getValue(i.status)).addAllTeamIds(i.teamIds)
            .setReportedAt(ts(i.reportedAt)).setPostmortemRequired(i.postmortemRequired).setResolutionNotes(i.resolutionNotes)
            .addAllAlertIds(i.alertIds).putAllLabels(i.labels).setCreatedBy(actor(i.createdBy))
            .setCreatedAt(ts(i.createdAt)).setUpdatedAt(ts(i.updatedAt)).setVersion(i.version)
        i.commanderId?.let { b.setCommanderId(it) }
        i.impactStartedAt?.let { b.setImpactStartedAt(ts(it)) }
        i.impactEndedAt?.let { b.setImpactEndedAt(ts(it)) }
        i.discoveredAt?.let { b.setDiscoveredAt(ts(it)) }
        i.acknowledgedAt?.let { b.setAcknowledgedAt(ts(it)) }
        i.resolvedAt?.let { b.setResolvedAt(ts(it)) }
        i.postmortemDueAt?.let { b.setPostmortemDueAt(ts(it)) }
        // Postmortems and runbooks are rare and large: the generic converter is good enough for them.
        i.postmortem?.let { b.setPostmortem(it.into(mayday.api.v1.Postmortem.newBuilder())) }
        i.runbook?.let { b.setRunbook(it.into(mayday.api.v1.Runbook.newBuilder())) }
        return b.build()
    }

    fun incidentPage(p: Page<mayday.incidents.domain.model.Incident>): IncidentPage = IncidentPage.newBuilder()
        .also { b -> p.items.forEach { b.addItems(incident(it)) }; p.nextCursor?.let { b.setNextCursor(it) } }
        .build()

    fun event(e: DomainEvent): Event = Event.newBuilder()
        .setType(e.type).setSubjectId(e.subjectId).setAt(ts(e.at)).addAllTeamIds(e.teamIds).putAllData(e.data).putAllItem(e.item).setTraceparent(e.traceparent)
        .build()
}
