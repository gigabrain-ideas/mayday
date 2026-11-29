package mayday

import kotlinx.coroutines.async
import kotlinx.coroutines.delay

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import mayday.agents.AgentAction
import mayday.agents.AgentInput
import mayday.agents.AgentTrigger
import mayday.agents.Delivery
import mayday.agents.RunStatus
import mayday.agents.SubjectKind
import mayday.alerting.AlertFilter
import mayday.alerting.AlertSignal
import mayday.alerting.AlertStatus
import mayday.identity.OrgRole
import mayday.identity.TokenScope
import mayday.incidents.EntryKind
import mayday.incidents.IncidentPatch
import mayday.incidents.IncidentStatus
import mayday.incidents.NewIncident
import mayday.policy.domain.model.Enforcement
import mayday.policy.domain.model.Keys
import mayday.policy.domain.model.Scope
import mayday.policy.domain.model.SettingLocked
import mayday.shared.domain.model.ActorKind
import mayday.shared.domain.model.Forbidden
import mayday.shared.domain.model.Invalid
import mayday.shared.domain.model.Severity
import mayday.shared.domain.model.Unauthenticated
import mayday.shared.domain.model.Unavailable
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@ComponentTest
class PolicyTest {
    @org.springframework.beans.factory.annotation.Autowired private lateinit var f: Fixture
    @org.springframework.beans.factory.annotation.Autowired private lateinit var agents: mayday.agents.AgentService
    @org.springframework.beans.factory.annotation.Autowired private lateinit var alerts: mayday.alerting.AlertService
    @org.springframework.beans.factory.annotation.Autowired private lateinit var identity: mayday.identity.IdentityService
    @org.springframework.beans.factory.annotation.Autowired private lateinit var incidents: mayday.incidents.IncidentService
    @org.springframework.beans.factory.annotation.Autowired private lateinit var maydayTools: mayday.tools.MaydayTools
    @org.springframework.beans.factory.annotation.Autowired private lateinit var tools: mayday.agents.ToolCatalog
    private val policy get() = f.policy

    @Test
    fun `defaults apply when nothing is set`() = suspendTest {
        assertEquals("SEV2", policy.effective(listOf(f.team.id))[Keys.POSTMORTEM_MIN_SEVERITY])
    }

    @Test
    fun `team admins override within the admin minimum and cannot go below it`() = suspendTest {
        policy.set(f.admin, Scope.ORG, "org", Keys.POSTMORTEM_MIN_SEVERITY, "SEV2", Enforcement.MINIMUM)
        policy.set(f.lead, Scope.TEAM, f.team.id, Keys.POSTMORTEM_MIN_SEVERITY, "SEV4", Enforcement.NONE)
        assertEquals("SEV4", policy.effective(listOf(f.team.id))[Keys.POSTMORTEM_MIN_SEVERITY])
        assertFailsWith<SettingLocked> { policy.set(f.lead, Scope.TEAM, f.team.id, Keys.POSTMORTEM_MIN_SEVERITY, "SEV1", Enforcement.NONE) }
        assertFailsWith<SettingLocked> { policy.set(f.lead, Scope.TEAM, f.team.id, Keys.POSTMORTEM_MIN_SEVERITY, "NONE", Enforcement.NONE) }
    }

    @Test
    fun `locked settings cannot change and a change request grants an exception`() = suspendTest {
        policy.set(f.admin, Scope.ORG, "org", Keys.AGENT_AUTO_ANALYSIS, "false", Enforcement.LOCKED)
        assertFailsWith<SettingLocked> { policy.set(f.lead, Scope.TEAM, f.team.id, Keys.AGENT_AUTO_ANALYSIS, "true", Enforcement.NONE) }
        val cr = policy.requestChange(f.lead, Scope.TEAM, f.team.id, Keys.AGENT_AUTO_ANALYSIS, "true", "Our agent is safe")
        assertFailsWith<Forbidden> { policy.decide(f.lead, cr.id, true, "") }
        policy.decide(f.admin, cr.id, true, "OK")
        assertEquals("true", policy.effective(listOf(f.team.id))[Keys.AGENT_AUTO_ANALYSIS])
        assertEquals("false", policy.effective(listOf(f.other.id))[Keys.AGENT_AUTO_ANALYSIS])
    }

    @Test
    fun `only admins enforce and members cannot change team settings`() = suspendTest {
        assertFailsWith<Forbidden> { policy.set(f.lead, Scope.TEAM, f.team.id, Keys.POSTMORTEM_DUE_DAYS, "5", Enforcement.LOCKED) }
        assertFailsWith<Forbidden> { policy.set(f.member, Scope.TEAM, f.team.id, Keys.POSTMORTEM_DUE_DAYS, "5", Enforcement.NONE) }
        assertFailsWith<Forbidden> { policy.set(f.lead, Scope.TEAM, f.other.id, Keys.POSTMORTEM_DUE_DAYS, "5", Enforcement.NONE) }
        assertFailsWith<Invalid> { policy.set(f.admin, Scope.TEAM, f.team.id, Keys.POSTMORTEM_DUE_DAYS, "500", Enforcement.NONE) }
        assertFailsWith<Invalid> { policy.set(f.admin, Scope.TEAM, f.team.id, Keys.INCIDENT_PREFIX, "X", Enforcement.NONE) }
    }

    @Test
    fun `multi-team values resolve to the strictest`() = suspendTest {
        policy.set(f.admin, Scope.TEAM, f.team.id, Keys.POSTMORTEM_MIN_SEVERITY, "SEV4", Enforcement.NONE)
        policy.set(f.admin, Scope.TEAM, f.other.id, Keys.POSTMORTEM_MIN_SEVERITY, "SEV1", Enforcement.NONE)
        assertEquals("SEV4", policy.effective(listOf(f.team.id, f.other.id))[Keys.POSTMORTEM_MIN_SEVERITY])
    }

    @Test
    fun `project settings apply to their teams`() = suspendTest {
        policy.set(f.admin, Scope.PROJECT, f.project.id, Keys.POSTMORTEM_DUE_DAYS, "3", Enforcement.NONE)
        assertEquals("3", policy.effective(listOf(f.team.id))[Keys.POSTMORTEM_DUE_DAYS])
        assertEquals("7", policy.effective(listOf(f.other.id))[Keys.POSTMORTEM_DUE_DAYS])
    }
}

@ComponentTest
class IncidentTest {
    @org.springframework.beans.factory.annotation.Autowired private lateinit var f: Fixture
    @org.springframework.beans.factory.annotation.Autowired private lateinit var agents: mayday.agents.AgentService
    @org.springframework.beans.factory.annotation.Autowired private lateinit var alerts: mayday.alerting.AlertService
    @org.springframework.beans.factory.annotation.Autowired private lateinit var identity: mayday.identity.IdentityService
    @org.springframework.beans.factory.annotation.Autowired private lateinit var incidents: mayday.incidents.IncidentService
    @org.springframework.beans.factory.annotation.Autowired private lateinit var maydayTools: mayday.tools.MaydayTools
    @org.springframework.beans.factory.annotation.Autowired private lateinit var tools: mayday.agents.ToolCatalog
    private val svc get() = incidents

    @Test
    fun `incidents get monotonic keys with the configured prefix`() = suspendTest {
        val a = svc.declare(f.member, NewIncident("A", severity = Severity.SEV3, teamIds = listOf("checkout")))
        f.policy.set(f.admin, Scope.ORG, "org", Keys.INCIDENT_PREFIX, "OPS", Enforcement.NONE)
        val b = svc.declare(f.member, NewIncident("B", severity = Severity.SEV3, teamIds = listOf(f.team.id)))
        assertEquals("INC-1", a.key)
        assertEquals("OPS-2", b.key)
        assertEquals(b.id, svc.get(f.viewer, "OPS-2").id)
        assertEquals(b.id, svc.get(f.viewer, "2").id)
    }

    @Test
    fun `postmortem is mandatory by policy and gets a due date on resolution`() = suspendTest {
        val i = svc.declare(f.member, NewIncident("Down", severity = Severity.SEV1, teamIds = listOf(f.team.id)))
        assertTrue(i.postmortemRequired)
        assertFailsWith<Invalid> { svc.update(f.member, i.key, IncidentPatch(postmortemRequired = false)) }
        val r = svc.update(f.member, i.key, IncidentPatch(status = IncidentStatus.RESOLVED))
        assertNotNull(r.resolvedAt)
        assertNotNull(r.impactEndedAt)
        assertEquals(Duration.ofDays(7), Duration.between(r.resolvedAt, r.postmortemDueAt))
        val low = svc.declare(f.member, NewIncident("Slow", severity = Severity.SEV4, teamIds = listOf(f.team.id)))
        assertFalse(low.postmortemRequired)
        assertTrue(svc.update(f.member, low.key, IncidentPatch(postmortemRequired = true)).postmortemRequired)
    }

    @Test
    fun `reopening clears the resolution time`() = suspendTest {
        val i = svc.declare(f.member, NewIncident("X", severity = Severity.SEV3, teamIds = listOf(f.team.id)))
        svc.update(f.member, i.key, IncidentPatch(status = IncidentStatus.RESOLVED))
        val reopened = svc.update(f.member, i.key, IncidentPatch(status = IncidentStatus.INVESTIGATING))
        assertNull(reopened.resolvedAt)
    }

    @Test
    fun `every change is on the timeline`() = suspendTest {
        val i = svc.declare(f.member, NewIncident("X", severity = Severity.SEV3, teamIds = listOf(f.team.id)))
        svc.update(f.member, i.key, IncidentPatch(severity = Severity.SEV2, status = IncidentStatus.IDENTIFIED, title = "Y"))
        svc.addEntry(f.member, i.key, "Rolled back")
        val kinds = svc.timeline(f.viewer, i.key).map { it.kind }
        assertEquals(listOf(EntryKind.STATUS, EntryKind.ALERT, EntryKind.STATUS, EntryKind.SEVERITY, EntryKind.FIELD, EntryKind.NOTE), kinds)
    }

    @Test
    fun `viewers read but cannot write and stale versions are rejected`() = suspendTest {
        val i = svc.declare(f.member, NewIncident("X", severity = Severity.SEV3, teamIds = listOf(f.team.id)))
        assertFailsWith<Forbidden> { svc.declare(f.viewer, NewIncident("X", severity = Severity.SEV3, teamIds = listOf(f.team.id))) }
        assertFailsWith<Forbidden> { svc.addEntry(f.viewer, i.key, "hi") }
        svc.update(f.member, i.key, IncidentPatch(title = "new"))
        assertFailsWith<mayday.shared.domain.model.Conflict> { svc.update(f.member, i.key, IncidentPatch(title = "stale", version = 1)) }
    }

    @Test
    fun `incidents need a title and a known team`() = suspendTest {
        assertFailsWith<Invalid> { svc.declare(f.member, NewIncident(" ", severity = Severity.SEV3, teamIds = listOf(f.team.id))) }
        assertFailsWith<mayday.shared.domain.model.NotFound> { svc.declare(f.member, NewIncident("X", severity = Severity.SEV3, teamIds = listOf("nope"))) }
        assertFailsWith<Invalid> { svc.declare(f.member, NewIncident("X", severity = Severity.SEV3, teamIds = emptyList())) }
    }
}

@ComponentTest
@org.springframework.context.annotation.Import(TestClockConfig::class)
class AlertAnnounceWindowTest {
    @org.springframework.beans.factory.annotation.Autowired private lateinit var clock: TestClock
    @org.springframework.beans.factory.annotation.Autowired private lateinit var f: Fixture
    @org.springframework.beans.factory.annotation.Autowired private lateinit var alerts: mayday.alerting.AlertService

    @Test
    fun `repeats that change only the count announce at most one event in 10 seconds`() = suspendTest {
        val events = java.util.concurrent.CopyOnWriteArrayList<mayday.shared.domain.model.DomainEvent>()
        f.events.subscribe { if (it.type == "alert.updated") events += it }
        val signal = AlertSignal("Noisy probe", Severity.SEV4, "checkout")
        alerts.ingest(f.member, signal)
        repeat(100) { alerts.ingest(f.member, signal) }
        assertEquals(1, events.size)
        clock.at = clock.at.plusSeconds(11)
        alerts.ingest(f.member, signal)
        assertEquals(2, events.size)
        alerts.ingest(f.member, signal.copy(severity = Severity.SEV2))
        assertEquals(3, events.size, "a severity change is announced at once")
    }
}

/** Runs a hook after the alerts for added teams are raised, like a concurrent writer. */
class HookedIncidentAlerts(private val real: mayday.alerting.AlertService) : mayday.incidents.IncidentAlerts by real {
    var afterAddedTeams: suspend () -> Unit = {}

    override suspend fun raiseForAddedTeams(incident: mayday.incidents.Incident, teamIds: List<String>, actor: mayday.shared.domain.model.Actor) =
        real.raiseForAddedTeams(incident, teamIds, actor).also { afterAddedTeams() }
}

@org.springframework.boot.test.context.TestConfiguration(proxyBeanMethods = false)
class HookedIncidentAlertsConfig {
    @org.springframework.context.annotation.Bean @org.springframework.context.annotation.Primary
    fun hookedIncidentAlerts(@org.springframework.context.annotation.Lazy real: mayday.alerting.AlertService) = HookedIncidentAlerts(real)
}

@ComponentTest
@org.springframework.context.annotation.Import(HookedIncidentAlertsConfig::class)
class AlertRaceTest {
    @org.springframework.beans.factory.annotation.Autowired private lateinit var f: Fixture
    @org.springframework.beans.factory.annotation.Autowired private lateinit var alerts: mayday.alerting.AlertService
    @org.springframework.beans.factory.annotation.Autowired private lateinit var incidents: mayday.incidents.IncidentService
    @org.springframework.beans.factory.annotation.Autowired private lateinit var hook: HookedIncidentAlerts

    @Test
    fun `alerts raised by an update that loses a race are withdrawn`() = suspendTest {
        val inc = incidents.declare(f.member, NewIncident("Checkout returns errors", severity = Severity.SEV2, teamIds = listOf(f.team.id)))
        hook.afterAddedTeams = { incidents.update(f.lead, inc.key, IncidentPatch(title = "Concurrent change")) }
        assertFailsWith<mayday.shared.domain.model.Conflict> { incidents.update(f.member, inc.key, IncidentPatch(teamIds = listOf(f.team.id, f.other.id))) }
        val orphan = alerts.list(f.admin, AlertFilter(), null, 100).items.single { it.teamId == f.other.id }
        assertEquals(AlertStatus.RESOLVED, orphan.status, "no alert stays firing without a link")
        assertEquals(inc.alertIds, incidents.get(f.admin, inc.key).alertIds)
    }
}

@ComponentTest
class AlertTest {
    @org.springframework.beans.factory.annotation.Autowired private lateinit var f: Fixture
    @org.springframework.beans.factory.annotation.Autowired private lateinit var agents: mayday.agents.AgentService
    @org.springframework.beans.factory.annotation.Autowired private lateinit var alerts: mayday.alerting.AlertService
    @org.springframework.beans.factory.annotation.Autowired private lateinit var identity: mayday.identity.IdentityService
    @org.springframework.beans.factory.annotation.Autowired private lateinit var incidents: mayday.incidents.IncidentService
    @org.springframework.beans.factory.annotation.Autowired private lateinit var maydayTools: mayday.tools.MaydayTools
    @org.springframework.beans.factory.annotation.Autowired private lateinit var tools: mayday.agents.ToolCatalog
    private val svc get() = alerts

    @Test
    fun `severe alerts open an incident and duplicates only count`() = suspendTest {
        val r1 = svc.ingest(f.member, AlertSignal("DB down", Severity.SEV1, "checkout"))
        assertTrue(r1.created)
        assertNotNull(r1.incidentKey)
        val r2 = svc.ingest(f.member, AlertSignal("DB down", Severity.SEV1, "checkout"))
        assertFalse(r2.created)
        assertEquals(2, r2.alert.count)
        assertEquals(r1.alert.incidentId, r2.alert.incidentId)
    }

    @Test
    fun `every alert change announces the number of firing alerts`() = suspendTest {
        val events = java.util.concurrent.CopyOnWriteArrayList<mayday.shared.domain.model.DomainEvent>()
        f.events.subscribe { events += it }
        val a = svc.ingest(f.member, AlertSignal("Disk 80%", Severity.SEV4, "checkout")).alert
        svc.ingest(f.member, AlertSignal("Disk 90%", Severity.SEV4, "checkout"))
        svc.acknowledge(f.member, a.id)
        assertEquals(listOf("1", "2", "1"), events.filter { it.type == "alert.created" || it.type == "alert.updated" }.map { it.data["firing"] })
    }

    @Test
    fun `alert events carry the list row and nothing beyond the allow-list`() = suspendTest {
        val events = java.util.concurrent.CopyOnWriteArrayList<mayday.shared.domain.model.DomainEvent>()
        f.events.subscribe { events += it }
        val secret = "s3cret-" + "x".repeat(5_000)
        svc.ingest(f.member, AlertSignal("Disk ${"é".repeat(400)}", Severity.SEV4, "checkout", description = secret, labels = mapOf("token" to secret)))
        val item = events.single { it.type == "alert.created" }.item
        assertEquals(setOf("id", "title", "severity", "status", "teamId", "source", "count", "firstSeenAt", "lastSeenAt"), item.keys)
        assertTrue(item.values.none { "s3cret" in it }, "no description or labels in the item")
        assertEquals(mayday.shared.domain.model.ITEM_TITLE_CHARS, item.getValue("title").length)
        assertTrue(item.entries.sumOf { it.key.length + it.value.toByteArray().size } <= mayday.shared.domain.model.ITEM_MAX_BYTES)
    }

    @Test
    fun `minor alerts do not open incidents`() = suspendTest {
        assertNull(svc.ingest(f.member, AlertSignal("Disk 70%", Severity.SEV4, "checkout")).incidentKey)
    }

    @Test
    fun `resolve signals resolve and a quick refire reopens the same alert`() = suspendTest {
        val a = svc.ingest(f.member, AlertSignal("Flappy", Severity.SEV3, "checkout", fingerprint = "fp1")).alert
        val resolved = svc.ingest(f.member, AlertSignal("Flappy", Severity.SEV3, "checkout", fingerprint = "fp1", status = AlertStatus.RESOLVED))
        assertEquals(AlertStatus.RESOLVED, resolved.alert.status)
        val again = svc.ingest(f.member, AlertSignal("Flappy", Severity.SEV3, "checkout", fingerprint = "fp1"))
        assertEquals(a.id, again.alert.id)
        assertEquals(AlertStatus.FIRING, again.alert.status)
    }

    @Test
    fun `a declared incident raises one linked alert for each responder team`() = suspendTest {
        val inc = incidents.declare(f.member, NewIncident("Checkout returns errors", "5xx on pay", Severity.SEV2, listOf(f.team.id, f.other.id)))
        val raised = svc.list(f.admin, AlertFilter(), null, 100).items
        assertEquals(setOf(f.team.id, f.other.id), raised.map { it.teamId }.toSet())
        assertEquals(raised.map { it.id }.toSet(), inc.alertIds.toSet())
        raised.forEach {
            assertEquals(inc.id, it.incidentId)
            assertEquals(AlertStatus.FIRING, it.status)
            assertEquals(Severity.SEV2, it.severity)
            assertEquals("mayday", it.source)
            assertEquals("${inc.key}: Checkout returns errors", it.title)
        }
        assertEquals(2, incidents.timeline(f.admin, inc.key).count { it.kind == EntryKind.ALERT })
    }

    @Test
    fun `a team added before anybody acknowledges gets a linked alert`() = suspendTest {
        val inc = incidents.declare(f.member, NewIncident("Checkout returns errors", severity = Severity.SEV2, teamIds = listOf(f.team.id)))
        val next = incidents.update(f.member, inc.key, IncidentPatch(teamIds = listOf(f.team.id, f.other.id)))
        assertEquals(2, next.version, "the incident is written once with the new link")
        val added = svc.list(f.admin, AlertFilter(), null, 100).items.single { it.teamId == f.other.id }
        assertEquals(inc.alertIds + added.id, next.alertIds)
        assertEquals(AlertStatus.FIRING, added.status)
        assertEquals(inc.id, added.incidentId)
        assertEquals(2, incidents.timeline(f.admin, inc.key).count { it.kind == EntryKind.ALERT })
    }

    @Test
    fun `a team added after the incident is acknowledged gets no alert`() = suspendTest {
        val inc = incidents.declare(f.member, NewIncident("Checkout returns errors", severity = Severity.SEV2, teamIds = listOf(f.team.id)))
        incidents.update(f.member, inc.key, IncidentPatch(status = IncidentStatus.IDENTIFIED))
        val next = incidents.update(f.member, inc.key, IncidentPatch(teamIds = listOf(f.team.id, f.other.id)))
        assertEquals(inc.alertIds, next.alertIds)
        assertTrue(svc.list(f.admin, AlertFilter(), null, 100).items.none { it.teamId == f.other.id })
    }

    @Test
    fun `a team added after one of the incident alerts is acknowledged gets no alert`() = suspendTest {
        val inc = incidents.declare(f.member, NewIncident("Checkout returns errors", severity = Severity.SEV2, teamIds = listOf(f.team.id)))
        svc.acknowledge(f.member, inc.alertIds.single())
        val next = incidents.update(f.member, inc.key, IncidentPatch(teamIds = listOf(f.team.id, f.other.id)))
        assertEquals(inc.alertIds, next.alertIds)
    }

    @Test
    fun `a team removed and added again gets no second alert`() = suspendTest {
        val inc = incidents.declare(f.member, NewIncident("Checkout returns errors", severity = Severity.SEV2, teamIds = listOf(f.team.id, f.other.id)))
        incidents.update(f.member, inc.key, IncidentPatch(teamIds = listOf(f.team.id)))
        val next = incidents.update(f.member, inc.key, IncidentPatch(teamIds = listOf(f.team.id, f.other.id)))
        assertEquals(inc.alertIds, next.alertIds)
        assertEquals(2, svc.list(f.admin, AlertFilter(), null, 100).items.size)
    }

    @Test
    fun `a team added in the same change that acknowledges the incident gets no alert`() = suspendTest {
        val inc = incidents.declare(f.member, NewIncident("Checkout returns errors", severity = Severity.SEV2, teamIds = listOf(f.team.id)))
        val next = incidents.update(f.member, inc.key, IncidentPatch(status = IncidentStatus.IDENTIFIED, teamIds = listOf(f.team.id, f.other.id)))
        assertEquals(inc.alertIds, next.alertIds)
    }

    @Test
    fun `a team added to a closed incident gets no alert`() = suspendTest {
        val inc = incidents.declare(f.member, NewIncident("Checkout returns errors", severity = Severity.SEV2, teamIds = listOf(f.team.id)))
        incidents.update(f.member, inc.key, IncidentPatch(status = IncidentStatus.RESOLVED))
        val next = incidents.update(f.member, inc.key, IncidentPatch(teamIds = listOf(f.team.id, f.other.id)))
        assertEquals(inc.alertIds, next.alertIds)
    }

    @Test
    fun `a team added with a stale version gets a conflict and no alert`() = suspendTest {
        val inc = incidents.declare(f.member, NewIncident("Checkout returns errors", severity = Severity.SEV2, teamIds = listOf(f.team.id)))
        incidents.update(f.member, inc.key, IncidentPatch(title = "Checkout returns 500"))
        assertFailsWith<mayday.shared.domain.model.Conflict> { incidents.update(f.member, inc.key, IncidentPatch(teamIds = listOf(f.team.id, f.other.id), version = inc.version)) }
        assertTrue(svc.list(f.admin, AlertFilter(), null, 100).items.none { it.teamId == f.other.id })
    }

    @Test
    fun `a team added to an incident that an alert opened gets a linked alert`() = suspendTest {
        val r = svc.ingest(f.member, AlertSignal("DB down", Severity.SEV1, "checkout"))
        val next = incidents.update(f.member, r.incidentKey!!, IncidentPatch(teamIds = listOf(f.team.id, f.other.id)))
        assertEquals(2, next.alertIds.size)
        assertEquals(f.other.id, svc.get(f.admin, next.alertIds.last()).teamId)
    }

    @Test
    fun `an incident that an alert opens raises no second alert`() = suspendTest {
        val r = svc.ingest(f.member, AlertSignal("DB down", Severity.SEV1, "checkout"))
        assertEquals(listOf(r.alert.id), svc.list(f.admin, AlertFilter(), null, 100).items.map { it.id })
        assertEquals(listOf(r.alert.id), incidents.get(f.admin, r.incidentKey!!).alertIds)
    }

    @Test
    fun `a refused declaration raises no alert`() = suspendTest {
        assertFailsWith<Forbidden> { incidents.declare(f.viewer, NewIncident("x", severity = Severity.SEV2, teamIds = listOf(f.team.id))) }
        assertTrue(svc.list(f.admin, AlertFilter(), null, 100).items.isEmpty())
    }

    @Test
    fun `ingest needs an ingest or write scope`() = suspendTest {
        val tok = identity.issueToken(f.member, "ro", setOf(TokenScope.READ), null)
        val p = identity.authenticate(tok.secret)
        assertFailsWith<Forbidden> { svc.ingest(p, AlertSignal("x", Severity.SEV3, "checkout")) }
    }
}

@ComponentTest
class IdentityTest {
    @org.springframework.beans.factory.annotation.Autowired private lateinit var f: Fixture
    @org.springframework.beans.factory.annotation.Autowired private lateinit var agents: mayday.agents.AgentService
    @org.springframework.beans.factory.annotation.Autowired private lateinit var alerts: mayday.alerting.AlertService
    @org.springframework.beans.factory.annotation.Autowired private lateinit var identity: mayday.identity.IdentityService
    @org.springframework.beans.factory.annotation.Autowired private lateinit var incidents: mayday.incidents.IncidentService
    @org.springframework.beans.factory.annotation.Autowired private lateinit var maydayTools: mayday.tools.MaydayTools
    @org.springframework.beans.factory.annotation.Autowired private lateinit var tools: mayday.agents.ToolCatalog

    @Test
    fun `api tokens authenticate with their scopes and can be revoked`() = suspendTest {
        val t = identity.issueToken(f.member, "cli", setOf(TokenScope.READ, TokenScope.ADMIN), null)
        val p = identity.authenticate(t.secret)
        assertEquals(f.memberUser.id, p.user!!.id)
        assertEquals(setOf(TokenScope.READ), p.scopes, "non-admins cannot get the admin scope")
        identity.revokeToken(f.member, t.token.id)
        assertFailsWith<Unauthenticated> { identity.authenticate(t.secret) }
    }

    @Test
    fun `delegated tokens carry the user identity and the agent as actor`() = suspendTest {
        val creds = agents.create(f.admin, AgentInput("Bot", delivery = Delivery.PULL, actions = setOf(AgentAction.ANALYZE), role = OrgRole.VIEWER))
        val agentPrincipal = identity.authenticate(creds.token!!.secret)
        assertTrue(agentPrincipal.isAgent)
        val subject = identity.principalForUser(f.memberUser)
        val obo = identity.exchange(subject, agentPrincipal, Duration.ofMinutes(5))
        val p = identity.authenticate(obo)
        assertTrue(p.isDelegated)
        assertEquals(f.memberUser.id, p.user!!.id)
        assertEquals(ActorKind.AGENT, p.actor.kind)
        assertEquals(OrgRole.MEMBER, p.role, "the user's RBAC applies, not the agent's")
        assertFailsWith<Forbidden> { identity.exchange(agentPrincipal, agentPrincipal, Duration.ofMinutes(5)) }
    }

    @Test
    fun `tampered or foreign tokens are rejected`() = suspendTest {
        assertFailsWith<Unauthenticated> { identity.authenticate("mdy_nope") }
        assertFailsWith<Unauthenticated> { identity.authenticate("a.b.c") }
    }
}

@ComponentTest
class AgentTest {
    @org.springframework.beans.factory.annotation.Autowired private lateinit var f: Fixture
    @org.springframework.beans.factory.annotation.Autowired private lateinit var agents: mayday.agents.AgentService
    @org.springframework.beans.factory.annotation.Autowired private lateinit var alerts: mayday.alerting.AlertService
    @org.springframework.beans.factory.annotation.Autowired private lateinit var identity: mayday.identity.IdentityService
    @org.springframework.beans.factory.annotation.Autowired private lateinit var incidents: mayday.incidents.IncidentService
    @org.springframework.beans.factory.annotation.Autowired private lateinit var maydayTools: mayday.tools.MaydayTools
    @org.springframework.beans.factory.annotation.Autowired private lateinit var tools: mayday.agents.ToolCatalog

    private suspend fun incident() = incidents.declare(f.member, NewIncident("Checkout down", severity = Severity.SEV2, teamIds = listOf(f.team.id)))

    @Test
    fun `without an LLM provider the built-in agent is not available`() = suspendTest {
        val i = incident()
        assertFailsWith<Unavailable> { agents.trigger(f.member, AgentAction.ANALYZE, SubjectKind.INCIDENT, i.key, null, "") }
    }

    @Test
    fun `manual analysis runs on behalf of the person who pressed the button`() = suspendTest {
        f.enableLlm()
        val i = incident()
        f.llm.toolCall("add_timeline_entry", buildJsonObject { put("ref", i.key); put("text", "Found errors in logs") })
        f.llm.answer("Summary: the pool is exhausted.")
        val run = agents.trigger(f.member, AgentAction.ANALYZE, SubjectKind.INCIDENT, i.key, null, "Focus on the database")
        val done = f.awaitRun(run.id)
        assertEquals(RunStatus.SUCCEEDED, done.status, done.error)
        assertEquals(f.memberUser.id, done.onBehalfOf)
        val entries = incidents.timeline(f.viewer, i.key)
        val toolEntry = entries.first { it.text == "Found errors in logs" }
        assertEquals(ActorKind.AGENT, toolEntry.actor.kind)
        assertEquals(f.memberUser.id, toolEntry.actor.onBehalfOf)
        assertTrue(entries.any { it.text.startsWith("Summary: the pool") })
        assertTrue(f.llm.requests.first().messages.first().blocks.first().toString().contains("Focus on the database"))
    }

    @Test
    fun `agents cannot do more than the delegating user`() = suspendTest {
        f.enableLlm()
        val i = incident()
        f.llm.toolCall("set_setting", buildJsonObject { put("scope", "ORG"); put("key", Keys.MCP_WRITE); put("value", "true") })
        f.llm.answer("tried")
        val done = f.awaitRun(agents.trigger(f.member, AgentAction.ANALYZE, SubjectKind.INCIDENT, i.key, null, "").id)
        assertEquals("false", f.policy.effective(emptyList())[Keys.MCP_WRITE])
        assertTrue(f.llm.requests.first().tools.none { it.name == "set_setting" })
        assertEquals(RunStatus.SUCCEEDED, done.status)
    }

    @Test
    fun `the built-in agent on an automatic run cannot declare incidents`() = suspendTest {
        f.enableLlm()
        f.llm.toolCall("create_incident", buildJsonObject { put("title", "Another problem"); put("severity", "SEV2"); put("teams", kotlinx.serialization.json.JsonArray(listOf(kotlinx.serialization.json.JsonPrimitive("checkout")))) })
        f.llm.answer("tried")
        alerts.ingest(f.member, AlertSignal("Errors", Severity.SEV2, "checkout"))
        eventually { agents.recentRuns(f.viewer, 10).any { it.agentId == "mayday" && it.status.terminal } }
        val run = agents.recentRuns(f.viewer, 10).single { it.agentId == "mayday" }
        assertNull(run.onBehalfOf)
        assertTrue(f.llm.requests.first().tools.none { it.name == "create_incident" }, "the tool is not offered")
        assertTrue(incidents.list(f.admin, mayday.incidents.IncidentFilter(), null, 100).items.none { it.title == "Another problem" })
    }

    @Test
    fun `the built-in agent declares incidents only on behalf of a person`() = suspendTest {
        val teams = buildJsonObject { put("title", "Another problem"); put("severity", "SEV2"); put("teams", kotlinx.serialization.json.JsonArray(listOf(kotlinx.serialization.json.JsonPrimitive("checkout")))) }
        val alone = mayday.identity.Principal(mayday.shared.domain.model.Actor(ActorKind.AGENT, "mayday", "Mayday agent"), null, OrgRole.MEMBER, setOf(TokenScope.READ, TokenScope.WRITE), "run-1")
        assertTrue(tools.tools(alone, true).none { it.name == "create_incident" })
        val refused = tools.call(alone, "create_incident", teams, true)
        assertTrue(refused.isError)
        assertEquals("not_found", refused.code, "a hidden tool cannot be called")
        assertTrue(incidents.list(f.admin, mayday.incidents.IncidentFilter(), null, 100).items.isEmpty())
        val forPerson = mayday.identity.Principal(mayday.shared.domain.model.Actor(ActorKind.AGENT, "mayday", "Mayday agent", onBehalfOf = f.memberUser.id), f.memberUser, OrgRole.MEMBER, mayday.identity.Principal.DELEGATED, "run-2")
        assertTrue(tools.tools(forPerson, true).any { it.name == "create_incident" })
        assertFalse(tools.call(forPerson, "create_incident", teams, true).isError)
        assertEquals("forbidden", maydayTools.call(alone, "create_incident", teams, true).code, "the tool refuses even when called directly")
    }

    @Test
    fun `external agents keep the tool to declare incidents`() = suspendTest {
        val creds = agents.create(f.admin, AgentInput("Watcher", delivery = Delivery.PULL, role = OrgRole.MEMBER))
        val external = identity.authenticate(creds.token!!.secret)
        f.policy.set(f.admin, Scope.ORG, "org", Keys.MCP_WRITE, "true", Enforcement.NONE)
        assertTrue(tools.tools(external, false).any { it.name == "create_incident" })
        val out = tools.call(external, "create_incident",
            buildJsonObject { put("title", "Disk is full"); put("severity", "SEV3"); put("teams", kotlinx.serialization.json.JsonArray(listOf(kotlinx.serialization.json.JsonPrimitive("checkout")))) }, false)
        assertFalse(out.isError, out.content)
    }

    @Test
    fun `viewers cannot start agents`() = suspendTest {
        f.enableLlm()
        val i = incident()
        assertFailsWith<Forbidden> { agents.trigger(f.viewer, AgentAction.ANALYZE, SubjectKind.INCIDENT, i.key, null, "") }
    }

    @Test
    fun `push agents receive a delegated token that acts as the user`() = suspendTest {
        val creds = agents.create(f.admin, AgentInput("Fixer", endpointUrl = "https://agent.example.com/hook", actions = setOf(AgentAction.PATCH)))
        val i = incident()
        val run = agents.trigger(f.member, AgentAction.PATCH, SubjectKind.INCIDENT, i.key, creds.agent.id, "")
        eventually { f.dispatcher.sent.isNotEmpty() }
        val payload = f.dispatcher.sent.single().second
        assertEquals(run.id, payload.run.id)
        assertEquals("http://mayday.test/mcp", payload.mcpUrl)
        val p = identity.authenticate(payload.delegatedToken!!)
        assertEquals(f.memberUser.id, p.user!!.id)
        assertEquals(run.id, p.runId)
        agents.complete(identity.authenticate(creds.token!!.secret), run.id, true, "PR #12 opened", "")
        assertEquals(RunStatus.AWAITING_APPROVAL, agents.run(f.viewer, run.id).status)
        assertEquals(RunStatus.SUCCEEDED, agents.approve(f.member, run.id).status)
    }

    @Test
    fun `failed deliveries mark the run as failed`() = suspendTest {
        f.dispatcher.fail = true
        val creds = agents.create(f.admin, AgentInput("Down", endpointUrl = "https://agent.example.com/hook", actions = setOf(AgentAction.ANALYZE)))
        val run = agents.trigger(f.member, AgentAction.ANALYZE, SubjectKind.INCIDENT, incident().key, creds.agent.id, "")
        assertEquals(RunStatus.FAILED, f.awaitRun(run.id).status)
    }

    @Test
    fun `pull agents claim queued runs and only the owner completes them`() = suspendTest {
        val a = agents.create(f.admin, AgentInput("Puller", delivery = Delivery.PULL, actions = setOf(AgentAction.RUNBOOK)))
        val b = agents.create(f.admin, AgentInput("Other", delivery = Delivery.PULL, actions = setOf(AgentAction.RUNBOOK)))
        val run = agents.trigger(f.member, AgentAction.RUNBOOK, SubjectKind.INCIDENT, incident().key, a.agent.id, "")
        val pa = identity.authenticate(a.token!!.secret)
        val pb = identity.authenticate(b.token!!.secret)
        assertTrue(agents.claim(pb, 5).isEmpty())
        val claimed = agents.claim(pa, 5).single()
        assertEquals(run.id, claimed.run.id)
        assertNotNull(claimed.delegatedToken)
        assertFailsWith<Forbidden> { agents.complete(pb, run.id, true, "x", "") }
        agents.complete(pa, run.id, true, "Runbook saved", "")
        assertFailsWith<mayday.shared.domain.model.Conflict> { agents.complete(pa, run.id, true, "again", "") }
    }

    @Test
    fun `alerts trigger automatic analysis only when policy allows`() = suspendTest {
        val creds = agents.create(f.admin, AgentInput("Auto", delivery = Delivery.PULL, actions = setOf(AgentAction.ANALYZE, AgentAction.REMEDIATE),
            triggers = listOf(AgentTrigger(minSeverity = Severity.SEV3, action = AgentAction.ANALYZE), AgentTrigger(minSeverity = Severity.SEV3, action = AgentAction.REMEDIATE))))
        alerts.ingest(f.member, AlertSignal("Errors", Severity.SEV2, "checkout"))
        eventually { agents.recentRuns(f.viewer, 10).any { it.agentId == creds.agent.id } }
        delay(100)
        val runs = agents.recentRuns(f.viewer, 10).filter { it.agentId == creds.agent.id }
        assertEquals(listOf(AgentAction.ANALYZE), runs.map { it.action }, "remediation is off by default")
        assertNull(runs.single().onBehalfOf)
        f.policy.set(f.admin, Scope.ORG, "org", Keys.AGENT_AUTO_ANALYSIS, "false", Enforcement.NONE)
        alerts.ingest(f.member, AlertSignal("Other errors", Severity.SEV2, "checkout"))
        delay(200)
        assertEquals(1, agents.recentRuns(f.viewer, 10).count { it.agentId == creds.agent.id })
    }

    @Test
    fun `postmortem and runbook generation write through the tools`() = suspendTest {
        f.enableLlm()
        val i = incident()
        f.llm.toolCall("set_postmortem", buildJsonObject { put("ref", i.key); put("summary", "Pool exhausted"); put("rootCause", "Config change") })
        f.llm.answer("Postmortem drafted.")
        f.awaitRun(agents.trigger(f.member, AgentAction.POSTMORTEM, SubjectKind.INCIDENT, i.key, null, "").id)
        assertEquals("Pool exhausted", incidents.get(f.viewer, i.key).postmortem!!.summary)
        f.llm.toolCall("save_runbook", buildJsonObject { put("ref", i.key); put("title", "Restore pool"); put("body", "1. Open the dashboard.") })
        f.llm.answer("Runbook saved.")
        f.awaitRun(agents.trigger(f.member, AgentAction.RUNBOOK, SubjectKind.INCIDENT, i.key, null, "").id)
        assertEquals("Restore pool", incidents.get(f.viewer, i.key).runbook!!.title)
        assertTrue(f.llm.requests.last().messages.first().blocks.first().toString().contains("ASD-STE100"))
    }
}

/** Two instances share storage and events, as replicas share PostgreSQL and LISTEN/NOTIFY. */
@ComponentTest
class PolicyReplicaTest {
    @org.springframework.beans.factory.annotation.Autowired private lateinit var f: Fixture
    @org.springframework.beans.factory.annotation.Autowired private lateinit var agents: mayday.agents.AgentService
    @org.springframework.beans.factory.annotation.Autowired private lateinit var alerts: mayday.alerting.AlertService
    @org.springframework.beans.factory.annotation.Autowired private lateinit var identity: mayday.identity.IdentityService
    @org.springframework.beans.factory.annotation.Autowired private lateinit var incidents: mayday.incidents.IncidentService
    @org.springframework.beans.factory.annotation.Autowired private lateinit var maydayTools: mayday.tools.MaydayTools
    @org.springframework.beans.factory.annotation.Autowired private lateinit var tools: mayday.agents.ToolCatalog
    private val replica = policyOf(f.store.ports(f.events), mayday.directory.domain.logic.DirectoryService(f.store.projects, f.store.teams, f.clock))

    @Test
    fun `another instance sees a direct setting change`() = suspendTest {
        assertEquals("false", replica.effective(listOf(f.team.id))[Keys.MCP_WRITE])
        f.policy.set(f.admin, Scope.TEAM, f.team.id, Keys.MCP_WRITE, "true", Enforcement.NONE)
        assertEquals("true", replica.effective(listOf(f.team.id))[Keys.MCP_WRITE])
    }

    @Test
    fun `another instance sees a setting from an approved change request`() = suspendTest {
        assertEquals("false", replica.effective(listOf(f.team.id))[Keys.MCP_WRITE])
        val cr = f.policy.requestChange(f.lead, Scope.TEAM, f.team.id, Keys.MCP_WRITE, "true", "Our agent writes the timeline")
        f.policy.decide(f.admin, cr.id, true, "ok")
        assertEquals("true", f.policy.effective(listOf(f.team.id))[Keys.MCP_WRITE])
        assertEquals("true", replica.effective(listOf(f.team.id))[Keys.MCP_WRITE], "the other instance keeps a stale cache")
    }
}

/** Alert intake runs as critical work, so storage keeps connections for it when reads saturate the pool. */
class IntakePriorityTest {
    @Test
    fun `alert intake writes run as critical work`() = suspendTest {
        val store = mayday.adapters.memory.MemoryStore(null)
        val seen = java.util.concurrent.CopyOnWriteArrayList<Boolean>()
        val alerts = object : mayday.alerting.AlertRepository by store.alerts {
            override suspend fun save(alert: mayday.alerting.Alert, expectedVersion: Long?) {
                seen += kotlin.coroutines.coroutineContext[mayday.shared.domain.model.CriticalWork.Key] != null
                store.alerts.save(alert, expectedVersion)
            }
        }
        val b = store.ports()
        val directory = mayday.directory.domain.logic.DirectoryService(b.projects, b.teams, b.clock)
        val app = Ports(
            b.projects, b.teams, b.users, b.tokens, b.settings, b.changeRequests, b.incidents, b.timeline, alerts,
            b.agents, b.runs, b.mcpServers, b.config, b.schedules, b.overrides, b.escalationPolicies, b.escalations, b.groups, b.runbooks, b.events,
        ).let { TestApp(AppSettings(secretKey = "test-secret"), it) }
        app.start()
        directory.createTeam("Checkout", "checkout", null)
        val admin = mayday.identity.User(mayday.shared.domain.model.Ids.new(), "admin@example.com", "admin", mayday.identity.OrgRole.ADMIN, emptyMap(), createdAt = java.time.Instant.now())
        store.users.save(admin)
        app.alerts.ingest(app.identity.principalForUser(admin), AlertSignal("Disk full", Severity.SEV4, "checkout"))
        assertTrue(seen.isNotEmpty() && seen.all { it }, "saves outside critical work: $seen")
    }
}

/** One load serves every tab that reloads the same list; a change during a load is never served from that load. */
class ListCacheTest {
    @Test
    fun `concurrent callers share one load`() = suspendTest {
        val cache = mayday.shared.domain.logic.ListCache<String, Int>(java.time.Clock.systemUTC())
        val loads = java.util.concurrent.atomic.AtomicInteger()
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val callers = List(100) { kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default).async { cache.get("k") { loads.incrementAndGet(); gate.await(); 42 } } }
        kotlinx.coroutines.delay(100)
        gate.complete(Unit)
        assertEquals(List(100) { 42 }, callers.map { it.await() })
        assertEquals(1, loads.get())
    }

    @Test
    fun `an invalidation during a load is not served from that load`() = suspendTest {
        val cache = mayday.shared.domain.logic.ListCache<String, Int>(java.time.Clock.systemUTC(), coalesce = java.time.Duration.ZERO)
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val old = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default).async { cache.get("k") { gate.await(); 1 } }
        kotlinx.coroutines.delay(50)
        cache.invalidate()
        assertEquals(2, cache.get("k") { 2 }, "a caller after the change starts a new load")
        gate.complete(Unit)
        assertEquals(1, old.await())
        assertEquals(2, cache.get("k") { 3 }, "the old load did not overwrite the new value")
    }

    @Test
    fun `during a storm of changes a key loads at most once in the coalesce time`() = suspendTest {
        val clock = TestClock()
        val cache = mayday.shared.domain.logic.ListCache<String, Int>(clock)
        val loads = java.util.concurrent.atomic.AtomicInteger()
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val first = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default).async { cache.get("k") { loads.incrementAndGet(); gate.await(); 1 } }
        kotlinx.coroutines.delay(50)
        repeat(20) { cache.invalidate() }
        val joined = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default).async { cache.get("k") { loads.incrementAndGet(); 2 } }
        kotlinx.coroutines.delay(50)
        gate.complete(Unit)
        assertEquals(1, first.await()); assertEquals(1, joined.await())
        assertEquals(1, loads.get(), "a caller within the coalesce time joins the running load")
        clock.at = clock.at.plusMillis(600)
        assertEquals(3, cache.get("k") { loads.incrementAndGet(); 3 }, "after the coalesce time a change is loaded")
    }

    @Test
    fun `an entry older than the time to live is loaded again`() = suspendTest {
        val clock = TestClock()
        val cache = mayday.shared.domain.logic.ListCache<String, Int>(clock)
        assertEquals(1, cache.get("k") { 1 })
        assertEquals(1, cache.get("k") { 2 })
        clock.at = clock.at.plusSeconds(31)
        assertEquals(3, cache.get("k") { 3 })
    }
}
