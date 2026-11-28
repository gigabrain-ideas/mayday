package mayday

import mayday.alerting.Alert
import mayday.alerting.AlertService
import mayday.alerting.AlertStatus
import mayday.alerting.AlertUpdate
import mayday.identity.OrgRole
import mayday.identity.TeamRole
import mayday.identity.User
import mayday.incidents.ActionItem
import mayday.incidents.EntryKind
import mayday.incidents.Incident
import mayday.incidents.IncidentStatus
import mayday.incidents.Postmortem
import mayday.incidents.PostmortemStatus
import mayday.incidents.TimelineEntry
import mayday.policy.Enforcement
import mayday.policy.Keys
import mayday.policy.Scope
import mayday.policy.SettingValue
import mayday.shared.Actor
import mayday.shared.ActorKind
import mayday.shared.Ids
import mayday.shared.Severity
import java.time.Duration
import java.time.Instant
import kotlin.random.Random

/**
 * Sample data for local trials and screenshots: the fictional "Acme Shop" that Mayday monitors, and Mayday itself.
 * Writes directly to the stores (no intake, no events, no audit records).
 *
 * Idempotent: every record has a deterministic id ([stableId]), every time derives from one anchor (the creation time of the demo
 * administrator, the first record written), and each record is inserted only when it is missing. A second run writes nothing; a run
 * that stopped halfway is completed. An incident is written after its alerts and timeline, so it is the last record of its group.
 * Callers: the `demo-data` command (compose: PostgreSQL, before Mayday starts) and Mayday at startup with MAYDAY_DEMO=true when the
 * store is still empty (`make demo`, the load test).
 */
object Demo {
    /** Label of every alert about the simulated application, so the live simulator and the history tell one story. */
    const val APP = "acme-shop"

    /**
     * [story] adds the alerts behind each past incident, resolved noise alerts and Mayday's own earlier alerts. Without it the
     * dataset is the same as before the story existed (same random sequence), so load test seeds stay comparable.
     */
    suspend fun seed(app: App, story: Boolean = true) {
        val p = app.ports
        val now = p.users.byEmail(ADMIN_EMAIL)?.createdAt ?: Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS)
        val d = app.directory
        suspend fun project(name: String, slug: String, description: String) = p.projects.bySlug(slug) ?: d.createProject(name, slug, description)
        suspend fun team(name: String, slug: String, projectId: String) = p.teams.bySlug(slug) ?: d.createTeam(name, slug, projectId)
        suspend fun alert(a: Alert) { if (p.alerts.get(a.id) == null) p.alerts.save(a, null) }
        suspend fun timeline(incidentId: String, entries: List<TimelineEntry>) {
            val have = p.timeline.list(incidentId).mapTo(HashSet()) { it.id }
            entries.filter { it.id !in have }.forEach { p.timeline.append(it) }
        }
        /** The stored incident, or [inc] saved with the next number. */
        suspend fun incident(inc: Incident): Incident {
            p.incidents.get(inc.id)?.let { return it }
            val n = p.incidents.nextNumber()
            return inc.copy(number = n, key = "INC-$n").also { p.incidents.save(it, null) }
        }
        suspend fun escalation(e: mayday.escalation.Escalation) { if (p.escalations.get(e.id) == null) p.escalations.save(e, null) }

        val payments = project("Payments", "payments", "Checkout, billing and payment processing")
        val platform = project("Platform", "platform", "Shared infrastructure")
        val checkout = team("Checkout", "checkout", payments.id)
        val billing = team("Billing", "billing", payments.id)
        val sre = team("SRE", "sre", platform.id)
        val identityTeam = team("Identity", "identity", platform.id)
        val teams = listOf(checkout, billing, sre, identityTeam)

        suspend fun user(email: String, name: String, role: OrgRole, t: Map<String, TeamRole>) =
            (p.users.byEmail(email) ?: User(stableId("user:$email"), email, name, role, t, createdAt = now)).copy(orgRole = role, teams = t, name = name).also { p.users.save(it) }
        val admin = user(ADMIN_EMAIL, "Alex Admin", OrgRole.ADMIN, mapOf(sre.id to TeamRole.ADMIN))
        val ana = user("ana@example.com", "Ana Responder", OrgRole.MEMBER, mapOf(checkout.id to TeamRole.ADMIN, billing.id to TeamRole.MEMBER))
        val sam = user("sam@example.com", "Sam Oncall", OrgRole.MEMBER, mapOf(sre.id to TeamRole.MEMBER, identityTeam.id to TeamRole.MEMBER, checkout.id to TeamRole.MEMBER))
        val lee = user("lee@example.com", "Lee Backend", OrgRole.MEMBER, mapOf(checkout.id to TeamRole.MEMBER, sre.id to TeamRole.MEMBER))
        user("vic@example.com", "Vic Viewer", OrgRole.VIEWER, emptyMap())
        val actorAna = Actor(ActorKind.USER, ana.id, ana.name)
        val actorAdmin = Actor(ActorKind.USER, admin.id, admin.name)
        val agent = Actor(ActorKind.AGENT, "mayday", "Mayday agent", ana.id)

        p.settings.save(SettingValue(Scope.ORG, "org", Keys.POSTMORTEM_MIN_SEVERITY, "SEV2", Enforcement.MINIMUM, updatedBy = actorAdmin, updatedAt = now))
        p.settings.save(SettingValue(Scope.ORG, "org", Keys.AGENT_AUTO_REMEDIATION, "false", Enforcement.LOCKED, updatedBy = actorAdmin, updatedAt = now))
        p.settings.save(SettingValue(Scope.PROJECT, payments.id, Keys.POSTMORTEM_MIN_SEVERITY, "SEV3", updatedBy = actorAdmin, updatedAt = now))
        p.settings.save(SettingValue(Scope.ORG, "org", Keys.MCP_WRITE, "true", updatedBy = actorAdmin, updatedAt = now))
        app.policy.invalidate()

        val monday = now.atZone(java.time.ZoneOffset.UTC).toLocalDate().with(java.time.DayOfWeek.MONDAY).atTime(9, 0).toInstant(java.time.ZoneOffset.UTC)
        fun rotation(team: mayday.directory.Team, name: String, unit: mayday.oncall.ShiftUnit, people: List<User>) = mayday.oncall.Schedule(
            stableId("schedule:${team.slug}:$name"), team.id, name, "Europe/Berlin", monday, 1, unit, people.map { it.id }, createdAt = now, updatedAt = now)
        val checkoutPrimary = rotation(checkout, "Primary", mayday.oncall.ShiftUnit.WEEKS, listOf(ana, sam, lee))
        val checkoutSecondary = rotation(checkout, "Secondary", mayday.oncall.ShiftUnit.WEEKS, listOf(lee, ana, sam))
        val srePrimary = rotation(sre, "Primary", mayday.oncall.ShiftUnit.DAYS, listOf(sam, lee, admin))
        listOf(checkoutPrimary, checkoutSecondary, srePrimary).forEach { if (p.schedules.get(it.id) == null) p.schedules.save(it, null) }

        fun target(s: mayday.oncall.Schedule) = mayday.escalation.EscalationTarget(mayday.escalation.TargetKind.SCHEDULE, s.id)
        fun target(u: User) = mayday.escalation.EscalationTarget(mayday.escalation.TargetKind.USER, u.id)
        fun level(minutes: Int, vararg t: mayday.escalation.EscalationTarget) = mayday.escalation.EscalationLevel(minutes, t.toList())
        val checkoutPolicy = mayday.escalation.EscalationPolicy(stableId("policy:checkout"), checkout.id, "Default", "Primary first, then Secondary, then the team owner.",
            listOf(level(5, target(checkoutPrimary)), level(10, target(checkoutSecondary)), level(15, target(ana))), 1, true, now, now)
        val sreLead = listOf(admin, lee).first { it.id != app.onCall.onCallFor(srePrimary.id, now) }
        val srePolicy = mayday.escalation.EscalationPolicy(stableId("policy:sre"), sre.id, "Default", "", listOf(level(10, target(srePrimary)), level(15, target(sreLead))), 0, true, now, now)
        listOf(checkoutPolicy, srePolicy).forEach { if (p.escalationPolicies.get(it.id) == null) p.escalationPolicies.save(it, null) }
        p.overrides.save(mayday.oncall.ScheduleOverride(stableId("override:checkout-primary"), checkoutPrimary.id, checkout.id, lee.id, now.plus(Duration.ofDays(2)),
            now.plus(Duration.ofDays(4)), "Sam is at a conference", ana.id, now))

        val titles = listOf(
            "Checkout API returns HTTP 502 for card payments" to checkout,
            "Invoice generation delayed by 40 minutes" to billing,
            "Elevated latency on the edge load balancers" to sre,
            "Login fails for SSO users in EU region" to identityTeam,
            "Payment webhook queue backlog" to billing,
            "Disk pressure on Kafka brokers" to sre,
            "Cart service memory leak after deploy" to checkout,
            "Token refresh errors in mobile app" to identityTeam,
            "DNS resolution failures in us-east" to sre,
            "Duplicate charges for a small set of orders" to checkout,
        )
        // The service and the alert rule behind each title, so past alerts look like the ones the simulator sends live.
        val causes = mapOf(
            checkout.id to listOf("checkout-api" to "CheckoutHighErrorRate", "cart" to "CartLatencyHigh"),
            billing.id to listOf("billing-worker" to "BillingQueueBacklog", "payments-gateway" to "PaymentProviderErrors"),
            sre.id to listOf("edge-lb" to "EdgeLatencyHigh", "kafka" to "KafkaDiskUsageHigh"),
            identityTeam.id to listOf("identity" to "LoginFailuresHigh", "identity" to "TokenRefreshErrors"),
        )
        val sources = listOf("grafana", "grafana", "grafana", "sentry", "cloudwatch")
        fun pastAlert(id: String, team: mayday.directory.Team, service: String, rule: String, sev: Severity, from: Instant, to: Instant, count: Long, incidentId: String?, source: String) =
            Alert(
                id = id, fingerprint = AlertService.fingerprint(source, rule, team.id, mapOf("service" to service, "app" to APP)),
                source = source, title = "$rule on $service", description = "Rule $rule fired for $service.",
                severity = sev, status = AlertStatus.RESOLVED, teamId = team.id,
                labels = mapOf("service" to service, "app" to APP, "alertname" to rule), incidentId = incidentId,
                firstSeenAt = from, lastSeenAt = to, count = count, acknowledgedBy = if (incidentId != null) actorAna else null,
                resolvedAt = to, resolvedBy = Actor.system,
            )

        val rnd = Random(42)
        val history = (0 until 46).map { i ->
            val (title, team) = titles[i % titles.size]
            val sev = Severity.entries[listOf(0, 1, 1, 2, 2, 2, 3, 3, 4)[rnd.nextInt(9)]]
            val start = now.minus(Duration.ofHours(rnd.nextLong(6, 24 * 60)))
            Triple(title, team, sev) to start
        }.sortedBy { it.second }
        for ((index, entry) in history.withIndex()) {
            val (t, start) = entry
            val (title, team, sev) = t
            val discovered = start.plus(Duration.ofMinutes(rnd.nextLong(1, 25)))
            val reported = discovered.plus(Duration.ofMinutes(rnd.nextLong(1, 10)))
            val ack = reported.plus(Duration.ofMinutes(rnd.nextLong(1, 15)))
            val resolved = ack.plus(Duration.ofMinutes(rnd.nextLong(10, 480)))
            val required = sev.atLeast(if (team.projectId == payments.id) Severity.SEV3 else Severity.SEV2)
            val published = required && rnd.nextInt(3) > 0
            val incidentId = stableId("incident:$index")
            val (service, rule) = if (story) causes.getValue(team.id)[rnd.nextInt(2)] else "" to ""
            val triggers = if (!story) emptyList() else (0 until rnd.nextInt(1, 4)).map { k ->
                pastAlert(stableId("incident:$index:alert:$k"), team, service, if (k == 0) rule else "${rule}Secondary", sev, start.plus(Duration.ofMinutes(k.toLong())), resolved,
                    rnd.nextLong(1, 40), incidentId, sources[rnd.nextInt(sources.size)])
            }
            triggers.forEach { alert(it) }
            val inc = Incident(
                id = incidentId, number = 0, key = "", title = title, alertIds = triggers.map { it.id },
                labels = if (story) mapOf("service" to service, "app" to APP) else emptyMap(),
                description = "Customers reported problems. The on-call engineer confirmed the impact with dashboards.",
                severity = sev, status = IncidentStatus.CLOSED, teamIds = listOf(team.id), commanderId = ana.id,
                impactStartedAt = start, impactEndedAt = resolved, discoveredAt = discovered, reportedAt = reported,
                acknowledgedAt = ack, resolvedAt = resolved, postmortemRequired = required,
                postmortemDueAt = if (required) resolved.plus(Duration.ofDays(7)) else null,
                postmortem = if (published) Postmortem(PostmortemStatus.PUBLISHED, "The service was degraded for some customers.",
                    "Some requests failed.", "A configuration change removed capacity.", "An alert fired.", "We rolled back the change.",
                    "Add a canary stage.", listOf(ActionItem("Add a canary stage to the deploy pipeline", "Ana Responder")), actorAna, resolved) else null,
                createdBy = actorAna, createdAt = reported, updatedAt = resolved,
            )
            timeline(inc.id, listOfNotNull(
                triggers.firstOrNull()?.let { a -> TimelineEntry(stableId("incident:$index:tl:alert"), inc.id, a.firstSeenAt, EntryKind.ALERT, Actor.system, "Alert from ${a.source}: ${a.title}") },
                TimelineEntry(stableId("incident:$index:tl:declared"), inc.id, reported, EntryKind.STATUS, actorAna, "Incident declared as $sev."),
                TimelineEntry(stableId("incident:$index:tl:resolved"), inc.id, resolved, EntryKind.STATUS, actorAna, "Status changed from MONITORING to RESOLVED."),
            ))
            incident(inc)
        }

        // Resolved alerts that opened no incident: short spikes and noise, as a real alert list has them.
        if (story) repeat(120) { i ->
            val team = teams[rnd.nextInt(teams.size)]
            val (service, rule) = causes.getValue(team.id)[rnd.nextInt(2)]
            val from = now.minus(Duration.ofMinutes(rnd.nextLong(30, 60L * 24 * 60)))
            val sev = listOf(Severity.SEV3, Severity.SEV4, Severity.SEV4, Severity.SEV5)[rnd.nextInt(4)]
            alert(pastAlert(stableId("noise:$i"), team, service, rule, sev, from, from.plus(Duration.ofMinutes(rnd.nextLong(2, 45))), rnd.nextLong(1, 6), null,
                sources[rnd.nextInt(sources.size)]))
        }
        // Mayday monitors Mayday: earlier alerts of the Grafana rules on Mayday's own metrics (deploy/observability).
        if (story) listOf("SlowHttpRequests" to Severity.SEV3, "DatabasePoolSaturated" to Severity.SEV2, "AgentRunsFailing" to Severity.SEV3, "JvmHeapHigh" to Severity.SEV4)
            .forEachIndexed { i, (rule, sev) ->
                val from = now.minus(Duration.ofDays(3L + i * 9)).minus(Duration.ofMinutes(rnd.nextLong(0, 600)))
                alert(Alert(
                    id = stableId("self:$rule"), fingerprint = AlertService.fingerprint("grafana", rule, sre.id, mapOf("service" to "mayday")),
                    source = "grafana", title = rule, description = "Grafana rule $rule on the metrics of Mayday itself.",
                    severity = sev, status = AlertStatus.RESOLVED, teamId = sre.id, labels = mapOf("service" to "mayday", "alertname" to rule),
                    firstSeenAt = from, lastSeenAt = from.plus(Duration.ofMinutes(12)), count = 4, resolvedAt = from.plus(Duration.ofMinutes(12)),
                    resolvedBy = Actor.system,
                ))
            }

        // Current incident with a rich timeline.
        val start = now.minus(Duration.ofMinutes(52))
        val currentId = stableId("incident:current")
        val currentAlert = Alert(
            id = stableId("incident:current:alert"), fingerprint = AlertService.fingerprint("prometheus", "CheckoutHighErrorRate", checkout.id, mapOf("service" to "checkout-api")),
            source = "prometheus", title = "CheckoutHighErrorRate: 5xx ratio above 5% for 5m", description = "checkout-api 5xx ratio is 12.4%",
            severity = Severity.SEV1, status = AlertStatus.ACKNOWLEDGED, teamId = checkout.id,
            labels = mapOf("service" to "checkout-api", "region" to "eu-west-1", "severity" to "critical"),
            firstSeenAt = start.plus(Duration.ofMinutes(3)), lastSeenAt = now.minus(Duration.ofMinutes(2)), count = 17,
            acknowledgedBy = actorAna, updates = listOf(AlertUpdate(start.plus(Duration.ofMinutes(9)), actorAna, "Acknowledged.")),
        )
        val current = Incident(
            id = currentId, number = 0, key = "", title = "Checkout API returns HTTP 502 for card payments",
            description = "About 12% of card payments fail with HTTP 502 since 14:05 UTC. PayPal and wallet payments are not affected.",
            severity = Severity.SEV1, status = IncidentStatus.IDENTIFIED, teamIds = listOf(checkout.id, sre.id), commanderId = ana.id,
            impactStartedAt = start, discoveredAt = start.plus(Duration.ofMinutes(3)), reportedAt = start.plus(Duration.ofMinutes(6)),
            acknowledgedAt = start.plus(Duration.ofMinutes(9)), postmortemRequired = true, alertIds = listOf(currentAlert.id),
            labels = mapOf("service" to "checkout-api", "region" to "eu-west-1"),
            resolutionNotes = "We rolled back checkout-api to v2024.11.3. The connection pool limit to the card processor was restored to 200. Error rate went back to 0.1% within 4 minutes.",
            createdBy = Actor.system, createdAt = start.plus(Duration.ofMinutes(6)), updatedAt = now.minus(Duration.ofMinutes(5)),
        )
        alert(currentAlert.copy(incidentId = currentId))
        val paged = currentAlert.firstSeenAt
        escalation(mayday.escalation.Escalation(currentAlert.id, checkout.id, checkoutPolicy.id, mayday.escalation.EscalationStatus.ACKNOWLEDGED, 1, 0, null,
            listOf(mayday.escalation.EscalationPage(paged, 1, 0, listOfNotNull(app.onCall.onCallFor(checkoutPrimary.id, paged))),
                mayday.escalation.EscalationPage(paged.plus(Duration.ofMinutes(5)), 2, 0, listOfNotNull(app.onCall.onCallFor(checkoutSecondary.id, paged)))),
            paged, start.plus(Duration.ofMinutes(9))))
        val tl = listOf(
            3L to (EntryKind.ALERT to (Actor.system to "Alert from prometheus: CheckoutHighErrorRate: 5xx ratio above 5% for 5m")),
            6L to (EntryKind.STATUS to (Actor.system to "Incident declared as SEV1 with status INVESTIGATING.")),
            7L to (EntryKind.AGENT to (Actor(ActorKind.AGENT, "mayday", "Mayday agent") to "Mayday agent started automatically: Analyze.")),
            9L to (EntryKind.NOTE to (actorAna to "I am incident commander. Joining the bridge.")),
            14L to (EntryKind.AGENT to (agent to "Summary: checkout-api returns 502 for card payments only.\nEvidence: errors started 2 minutes after deploy v2024.11.4; upstream 'card-processor' connection pool is exhausted (pool_wait_seconds p99 = 30s).\nProbable cause: the deploy reduced the pool size from 200 to 20.\nNext steps: roll back checkout-api to v2024.11.3.")),
            19L to (EntryKind.STATUS to (actorAna to "Status changed from INVESTIGATING to IDENTIFIED.")),
            23L to (EntryKind.NOTE to (actorAna to "Rollback to v2024.11.3 started.")),
            31L to (EntryKind.NOTE to (Actor(ActorKind.USER, "sam", "Sam Oncall") to "Error rate is at 0.1%. Monitoring.")),
        )
        timeline(currentId, tl.map { (m, v) -> TimelineEntry(stableId("incident:current:tl:$m"), currentId, start.plus(Duration.ofMinutes(m)), v.first, v.second.first, v.second.second) })
        incident(current)

        // Open alerts without incidents.
        listOf(
            Triple("KafkaDiskUsageHigh: broker-3 disk above 80%", sre, Severity.SEV3),
            Triple("IdentityTokenLatency: p99 above 800ms", identityTeam, Severity.SEV4),
            Triple("BillingJobRetries: retries above threshold", billing, Severity.SEV3),
        ).forEachIndexed { i, (title, team, sev) ->
            val at = now.minus(Duration.ofMinutes(15L + i * 23))
            val open = Alert(stableId("open:$i"), AlertService.fingerprint("prometheus", title, team.id, emptyMap()), "prometheus", title,
                severity = sev, teamId = team.id, firstSeenAt = at, lastSeenAt = now.minus(Duration.ofMinutes(1)), count = 3L + i)
            alert(open)
            if (team.id == sre.id) {
                escalation(mayday.escalation.Escalation(open.id, sre.id, srePolicy.id, mayday.escalation.EscalationStatus.ACTIVE, 1, 0, at.plus(Duration.ofMinutes(25)),
                    listOf(mayday.escalation.EscalationPage(at, 1, 0, listOfNotNull(app.onCall.onCallFor(srePrimary.id, at))),
                        mayday.escalation.EscalationPage(at.plus(Duration.ofMinutes(10)), 2, 0, listOf(sreLead.id))), at, at.plus(Duration.ofMinutes(10))))
            }
        }
        teams.size
    }

    const val ADMIN_EMAIL = "admin@example.com"

    /** A deterministic id for a demo record: the same [key] gives the same id in every run and every database. */
    fun stableId(key: String): String = mayday.shared.Crypto.sha256Hex("mayday-demo/$key").take(32)

    /** True when the store has incidents that the demo did not write (its first incident has a known id). */
    suspend fun foreignData(app: App): Boolean =
        app.ports.incidents.list(mayday.incidents.IncidentFilter(), null, 1).items.isNotEmpty() && app.ports.incidents.get(stableId("incident:0")) == null

    /**
     * Saves [secret] as an alert intake token of the demo administrator, so a local monitoring stack can send alerts
     * with a value that is known before Mayday starts (MAYDAY_DEMO_ALERT_TOKEN). Returns false and saves nothing when the
     * value is not an API token, or when the demo administrator does not exist.
     */
    suspend fun alertToken(app: App, secret: String): Boolean {
        val value = secret.trim()
        if (!value.startsWith("mdy_") || value.length < 24) return false
        val hash = mayday.shared.Crypto.sha256Hex(value)
        if (app.ports.tokens.byHash(hash) != null) return true
        val admin = app.ports.users.byEmail(ADMIN_EMAIL) ?: return false
        app.ports.tokens.save(mayday.identity.ApiToken(Ids.new(), "Local monitoring stack", mayday.identity.OwnerKind.USER, admin.id,
            hash, value.take(10), setOf(mayday.identity.TokenScope.ALERTS_INGEST), Instant.now()))
        return true
    }
}
