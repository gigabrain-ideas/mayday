package mayday.shared.application.grpc

import com.google.protobuf.Message
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put
import mayday.alerting.domain.model.Alert
import mayday.alerting.domain.model.AlertStatus
import mayday.api.v1.AlertPage
import mayday.api.v1.Event
import mayday.api.v1.IncidentPage
import mayday.incidents.domain.model.DayStats
import mayday.incidents.domain.model.Incident
import mayday.incidents.domain.model.IncidentDuration
import mayday.incidents.domain.model.IncidentStatus
import mayday.incidents.domain.model.Postmortem
import mayday.incidents.domain.model.Report
import mayday.incidents.domain.model.ReportQuery
import mayday.incidents.domain.model.TeamStats
import mayday.shared.domain.model.Actor
import mayday.shared.domain.model.ActorKind
import mayday.shared.domain.model.DomainEvent
import mayday.shared.domain.model.Page
import mayday.shared.domain.model.Severity
import mayday.shared.infrastructure.json.InstantSerializer
import mayday.shared.infrastructure.json.JSON
import mayday.shared.infrastructure.json.toJson
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import mayday.api.v1.Alert as AlertProto
import mayday.api.v1.Incident as IncidentProto
import mayday.api.v1.Severity as SeverityProto

/**
 * The direct mappers on the hot paths give the same protobuf as the generic converter (ProtoJson) for random values, and a fully
 * filled value sets every field of the message: a field added to a proto file and not to a mapper fails here.
 */
class ProtoMappersContractTest {
    private val r = Random(7)
    private val team = UUID(0, 1)

    private fun s() = List(r.nextInt(0, 12)) { "abcdé xyz-_/".random(r) }.joinToString("")

    private fun t() = Instant.ofEpochSecond(r.nextLong(1_600_000_000, 1_900_000_000), r.nextLong(0, 1_000_000_000))

    private fun <T> maybe(
        full: Boolean,
        v: () -> T,
    ): T? = if (full || r.nextBoolean()) v() else null

    private fun labels() = List(r.nextInt(0, 4)) { "k${r.nextInt(100)}" to s() }.toMap()

    private fun uid() = UUID(r.nextLong(), r.nextLong())

    private fun actor(full: Boolean = false): Actor {
        val name = if (full) "n" + s() else s()
        return when (if (full) ActorKind.AGENT else ActorKind.entries.random(r)) {
            ActorKind.USER -> Actor.User(uid(), name)
            ActorKind.AGENT -> Actor.Agent(uid(), name, maybe(full) { uid() })
            ActorKind.SYSTEM -> Actor.System(s(), name)
            ActorKind.INTEGRATION -> Actor.Integration(s(), name)
        }
    }

    private fun alert(full: Boolean = false) =
        Alert(
            id = uid(),
            fingerprint = s() + "f",
            source = s() + "s",
            title = s() + "t",
            description = if (full) "d" + s() else s(),
            severity = Severity.entries.random(r),
            status = if (full) AlertStatus.FIRING else AlertStatus.entries.random(r),
            teamIds = listOf(uid()),
            labels = if (full) labels() + ("k" to "v") else labels(),
            externalUrl = maybe(full) { "https://x/" + s() },
            runbookUrl =
                maybe(full) {
                    "https://rb/" +
                        s()
                },
            incidentId = maybe(full) { uid() },
            firstSeenAt = t(),
            lastSeenAt = t(),
            count = r.nextLong(1, 1_000),
            acknowledgedBy = maybe(full) { actor(full) },
            resolvedAt = maybe(full) { t() },
            resolvedBy = maybe(full) { actor(full) },
            resolvedUnderRunbook = maybe(full) { uid() },
            version = r.nextLong(1, 100),
        )

    private fun incident(full: Boolean = false): Incident {
        val impactStart = maybe(full) { t() }
        return incident(full, impactStart, impactStart?.let { start -> maybe(full) { start.plusSeconds(r.nextLong(1, 100_000)) } })
    }

    private fun incident(
        full: Boolean,
        impactStart: Instant?,
        impactEnd: Instant?,
    ) = Incident(
        id = uid(),
        number = r.nextLong(1, 100_000),
        key = "INC-" + r.nextInt(1, 999),
        title = "t" + s(),
        description = if (full) "d" + s() else s(),
        severity = Severity.entries.random(r),
        status = IncidentStatus.entries.random(r),
        teamIds = List(r.nextInt(1, 4)) { uid() },
        commanderId = maybe(full) { uid() },
        impactStartedAt = impactStart,
        impactEndedAt = impactEnd,
        discoveredAt = maybe(full) { t() },
        reportedAt = t(),
        acknowledgedAt = maybe(full) { t() },
        resolvedAt = maybe(full) { t() },
        postmortemRequired = full || r.nextBoolean(),
        postmortemDueAt = maybe(full) { t() },
        postmortem = maybe(full) { Postmortem(summary = s(), rootCause = s()) },
        resolutionNotes = if (full) "n" + s() else s(),
        alertIds = List(if (full) 2 else r.nextInt(0, 3)) { uid() },
        labels = if (full) labels() + ("k" to "v") else labels(),
        createdBy = actor(full),
        createdAt = t(),
        updatedAt = t(),
        version = r.nextLong(1, 100),
    )

    private fun event(full: Boolean = false) =
        DomainEvent(
            "t" + s(),
            uid(),
            t(),
            List(if (full) 2 else r.nextInt(0, 3)) { uid() },
            if (full) labels() + ("k" to "v") else labels(),
            if (full) labels() + ("id" to "x") else labels(),
            if (full) "00-" + "a".repeat(32) + "-" + "b".repeat(16) + "-01" else "",
        )

    @Test
    fun `alerts map like the generic converter`() =
        repeat(2_000) {
            val a = alert()
            assertEquals(a.toJson().into(AlertProto.newBuilder()).build(), ProtoMappers.alert(a), a.toString())
        }

    @Test
    fun `alert pages map like the generic converter`() =
        repeat(200) {
            val p = Page(List(r.nextInt(0, 5)) { alert() }, if (r.nextBoolean()) s() + "c" else null)
            val expected = AlertPage.newBuilder().addAllItems(p.items.map { it.toJson().into(AlertProto.newBuilder()).build() })
            p.nextCursor?.let { expected.setNextCursor(it) }
            assertEquals(expected.build(), ProtoMappers.alertPage(p))
        }

    @Test
    fun `incidents map like the generic converter`() =
        repeat(2_000) {
            val i = incident()
            assertEquals(i.toJson().into(IncidentProto.newBuilder()).build(), ProtoMappers.incident(i), i.toString())
        }

    @Test
    fun `incident pages map like the generic converter`() =
        repeat(200) {
            val p = Page(List(r.nextInt(0, 5)) { incident() }, if (r.nextBoolean()) s() + "c" else null)
            val expected = IncidentPage.newBuilder().addAllItems(p.items.map { it.toJson().into(IncidentProto.newBuilder()).build() })
            p.nextCursor?.let { expected.setNextCursor(it) }
            assertEquals(expected.build(), ProtoMappers.incidentPage(p))
        }

    @Test
    fun `events map like the generic converter`() =
        repeat(2_000) {
            val e = event()
            val json =
                buildJsonObject {
                    put("type", e.type)
                    put("subjectId", e.subjectId?.toString())
                    put("at", JSON.encodeToJsonElement(InstantSerializer, e.at))
                    put("teamIds", JSON.encodeToJsonElement(e.teamIds.map { it.toString() }))
                    put("data", JSON.encodeToJsonElement(e.data))
                    put("item", JSON.encodeToJsonElement(e.item))
                    put("traceparent", e.traceparent)
                }
            assertEquals(ProtoJson.merge(json, Event.newBuilder()).build(), ProtoMappers.event(e))
        }

    private fun report() =
        Report(
            ReportQuery(listOf(team), Instant.EPOCH, Instant.EPOCH.plusSeconds(86_400), listOf(Severity.SEV1)),
            5,
            2,
            3,
            10,
            4,
            mapOf(Severity.SEV1 to 2, Severity.SEV3 to 3),
            1.5,
            30.0,
            2.0,
            2,
            1,
            1,
            listOf(TeamStats(team, "Checkout", 5, 2, 12.25, 10)),
            listOf(DayStats(LocalDate.of(2026, 1, 2), mapOf(Severity.SEV1 to 1), 3)),
            listOf(IncidentDuration("INC-1", "Down", Severity.SEV1, IncidentStatus.RESOLVED, 90.0, listOf(team))),
        )

    @Test
    fun `a report maps every figure`() {
        val p = ProtoMappers.report(report())
        assertEquals(mapOf("SEV1" to 2, "SEV3" to 3), p.bySeverityMap)
        assertEquals(
            listOf(5, 2, 3, 10, 4, 2, 1, 1),
            listOf(
                p.incidents,
                p.open,
                p.resolved,
                p.alerts,
                p.alertsWithIncident,
                p.postmortemsRequired,
                p.postmortemsPublished,
                p.postmortemsOverdue,
            ),
        )
        assertEquals(listOf(1.5, 30.0, 2.0), listOf(p.mttaMinutes, p.mttrMinutes, p.mttdMinutes))
        with(p.byTeamList.single()) {
            assertEquals(
                listOf(team.toString(), "Checkout", 5, 2, 12.25, 10),
                listOf(teamId, teamName, incidents, open, mttrMinutes, alerts),
            )
        }
        with(p.byDayList.single()) { assertEquals(listOf("2026-01-02", mapOf("SEV1" to 1), 3), listOf(day, bySeverityMap, alerts)) }
        with(p.longestList.single()) {
            assertEquals(
                listOf("INC-1", "Down", SeverityProto.SEVERITY_SEV1, "RESOLVED", 90.0, listOf(team.toString())),
                listOf(key, title, severity, status, durationMinutes, teamIdsList),
            )
        }
    }

    @Test
    fun `a report leaves unknown means unset`() {
        val r = report()
        val p =
            ProtoMappers.report(
                r.copy(
                    mttaMinutes = null,
                    mttrMinutes = null,
                    mttdMinutes = null,
                    byTeam = r.byTeam.map { it.copy(mttrMinutes = null) },
                    longest = r.longest.map { it.copy(durationMinutes = null) },
                ),
            )
        assertEquals(listOf(false, false, false), listOf(p.hasMttaMinutes(), p.hasMttrMinutes(), p.hasMttdMinutes()))
        assertEquals(false, p.byTeamList.single().hasMttrMinutes())
        assertEquals(false, p.longestList.single().hasDurationMinutes())
    }

    @Test
    fun `a fully filled value sets every field of the message`() {
        assertAllSet(ProtoMappers.alert(alert(full = true)))
        assertAllSet(ProtoMappers.incident(incident(full = true)))
        assertAllSet(ProtoMappers.event(event(full = true)))
        assertAllSet(ProtoMappers.actor(actor(full = true)))
        assertAllSet(ProtoMappers.report(report()))
    }

    private fun assertAllSet(m: Message) {
        val missing = m.descriptorForType.fields.filter { f -> if (f.isRepeated) m.getRepeatedFieldCount(f) == 0 else !m.hasField(f) }
        assertTrue(missing.isEmpty(), "${m.descriptorForType.name} leaves out ${missing.map { it.name }}")
    }
}
