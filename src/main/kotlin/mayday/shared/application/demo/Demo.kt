package mayday.shared.application.demo

import mayday.agents.domain.model.INTERNAL_AGENT_ID
import mayday.alerting.domain.model.Alert
import mayday.alerting.domain.model.AlertStatus
import mayday.alerting.domain.secondary.AlertRepository
import mayday.alerting.domain.services.alertFingerprint
import mayday.history.domain.model.ActivityEntry
import mayday.history.domain.model.ActivityKind
import mayday.history.domain.model.Subject
import mayday.history.domain.secondary.ActivityRepository
import mayday.incidents.domain.model.ActionItem
import mayday.incidents.domain.model.Incident
import mayday.incidents.domain.model.IncidentFilter
import mayday.incidents.domain.model.IncidentStatus
import mayday.incidents.domain.model.Postmortem
import mayday.incidents.domain.model.PostmortemStatus
import mayday.incidents.domain.secondary.IncidentRepository
import mayday.oncall.domain.model.Escalation
import mayday.oncall.domain.model.EscalationLevel
import mayday.oncall.domain.model.EscalationPage
import mayday.oncall.domain.model.EscalationPolicy
import mayday.oncall.domain.model.EscalationStatus
import mayday.oncall.domain.model.EscalationTarget
import mayday.oncall.domain.model.PeriodUnit
import mayday.oncall.domain.model.Schedule
import mayday.oncall.domain.model.ScheduleOverride
import mayday.oncall.domain.model.ScheduleRotation
import mayday.oncall.domain.model.TargetKind
import mayday.oncall.domain.primary.OnCallSchedules
import mayday.oncall.domain.secondary.EscalationPolicyRepository
import mayday.oncall.domain.secondary.EscalationRepository
import mayday.oncall.domain.secondary.OverrideRepository
import mayday.oncall.domain.secondary.ScheduleRepository
import mayday.organization.domain.model.OrgRole
import mayday.organization.domain.model.Principal
import mayday.organization.domain.model.Team
import mayday.organization.domain.model.TeamRole
import mayday.organization.domain.model.User
import mayday.organization.domain.primary.OrganizationAdmin
import mayday.organization.domain.secondary.UserRepository
import mayday.organization.domain.services.asCaller
import mayday.policy.domain.model.Enforcement
import mayday.policy.domain.model.Keys
import mayday.policy.domain.model.Scope
import mayday.policy.domain.model.SettingValue
import mayday.policy.domain.secondary.SettingRepository
import mayday.policy.domain.services.PolicyService
import mayday.shared.domain.model.Actor
import mayday.shared.domain.model.ActorKind
import mayday.shared.domain.model.DomainEvent
import mayday.shared.domain.model.Ids
import mayday.shared.domain.model.IncidentKey
import mayday.shared.domain.model.Severity
import mayday.shared.domain.secondary.EventBus
import org.springframework.stereotype.Component
import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlin.random.Random

/** Sample data for local trials and screenshots. Runs only when the store has no incidents. */
@Component
class Demo(
    private val organization: OrganizationAdmin,
    private val onCall: OnCallSchedules,
    private val users: UserRepository,
    private val settings: SettingRepository,
    private val incidents: IncidentRepository,
    private val timeline: ActivityRepository,
    private val alerts: AlertRepository,
    private val schedules: ScheduleRepository,
    private val overrides: OverrideRepository,
    private val escalationPolicies: EscalationPolicyRepository,
    private val escalations: EscalationRepository,
    private val events: EventBus,
) {
    suspend fun seed() {
        if (incidents.list(IncidentFilter(), null, 1).items.isNotEmpty()) return
        val now = Instant.now()
        val teams =
            asCaller(Principal.system) {
                val payments = organization.createProject("Payments", "Checkout, billing and payment processing")
                val platform = organization.createProject("Platform", "Shared infrastructure")
                listOf(
                    organization.createTeam("Checkout", "checkout", payments.id),
                    organization.createTeam("Billing", "billing", payments.id),
                    organization.createTeam("SRE", "sre", platform.id),
                    organization.createTeam("Identity", "identity", platform.id),
                )
            }
        val (checkout, billing, sre, identityTeam) = teams

        suspend fun user(
            email: String,
            name: String,
            role: OrgRole,
            t: Map<UUID, TeamRole>,
        ) = (
            users.byEmail(
                email,
            ) ?: User(Ids.new(), email, name, role, t, createdAt = now)
        ).copy(orgRole = role, teams = t, name = name).also {
            users.save(it)
        }
        val admin = user(ADMIN_EMAIL, "Alex Admin", OrgRole.ADMIN, mapOf(sre.id to TeamRole.ADMIN))
        val ana =
            user(
                "ana@example.com",
                "Ana Responder",
                OrgRole.MEMBER,
                mapOf(
                    checkout.id to TeamRole.ADMIN,
                    billing.id to TeamRole.MEMBER,
                ),
            )
        val sam =
            user(
                "sam@example.com",
                "Sam Oncall",
                OrgRole.MEMBER,
                mapOf(
                    sre.id to TeamRole.MEMBER,
                    identityTeam.id to TeamRole.MEMBER,
                    checkout.id to TeamRole.MEMBER,
                ),
            )
        val lee = user("lee@example.com", "Lee Backend", OrgRole.MEMBER, mapOf(checkout.id to TeamRole.MEMBER, sre.id to TeamRole.MEMBER))
        user("vic@example.com", "Vic Viewer", OrgRole.VIEWER, emptyMap())
        val actorAna = Actor.User(ana.id, ana.name)
        val actorAdmin = Actor.User(admin.id, admin.name)
        val agent = Actor.Agent(INTERNAL_AGENT_ID, "Mayday agent", ana.id)

        settings.save(
            SettingValue(
                Scope.ORG,
                null,
                Keys.POSTMORTEM_MIN_SEVERITY,
                "SEV2",
                Enforcement.MINIMUM,
                updatedBy = actorAdmin,
                updatedAt = now,
            ),
        )
        settings.save(
            SettingValue(
                Scope.ORG,
                null,
                Keys.AGENT_AUTO_REMEDIATION,
                "false",
                Enforcement.LOCKED,
                updatedBy = actorAdmin,
                updatedAt = now,
            ),
        )
        settings.save(
            SettingValue(Scope.PROJECT, checkout.projectId, Keys.POSTMORTEM_MIN_SEVERITY, "SEV3", updatedBy = actorAdmin, updatedAt = now),
        )
        settings.save(SettingValue(Scope.ORG, null, Keys.MCP_WRITE, "true", updatedBy = actorAdmin, updatedAt = now))
        events.publish(DomainEvent(PolicyService.SETTING_CHANGED, null, now))

        val monday =
            now
                .atZone(
                    java.time.ZoneOffset.UTC,
                ).toLocalDate()
                .with(java.time.DayOfWeek.MONDAY)
                .atTime(9, 0)
                .toInstant(java.time.ZoneOffset.UTC)

        fun rotation(
            team: Team,
            name: String,
            unit: PeriodUnit,
            people: List<User>,
        ) = Schedule(
            Ids.new(),
            listOf(team.id),
            name,
            "Europe/Berlin",
            listOf(
                ScheduleRotation(
                    name,
                    monday,
                    1,
                    unit,
                    people.map {
                        it.id
                    },
                ),
            ),
            createdAt = now,
            updatedAt = now,
        )
        val checkoutPrimary = rotation(checkout, "Primary", PeriodUnit.WEEKS, listOf(ana, sam, lee))
        val checkoutSecondary = rotation(checkout, "Secondary", PeriodUnit.WEEKS, listOf(lee, ana, sam))
        val srePrimary = rotation(sre, "Primary", PeriodUnit.DAYS, listOf(sam, lee, admin))
        listOf(checkoutPrimary, checkoutSecondary, srePrimary).forEach { schedules.save(it, null) }

        fun target(s: Schedule) = EscalationTarget(TargetKind.SCHEDULE, s.id)

        fun target(u: User) = EscalationTarget(TargetKind.USER, u.id)

        fun level(
            minutes: Int,
            vararg t: EscalationTarget,
        ) = EscalationLevel(minutes, t.toList())
        val checkoutPolicy =
            EscalationPolicy(
                Ids.new(),
                checkout.id,
                "Default",
                "Primary first, then Secondary, then the team owner.",
                listOf(level(5, target(checkoutPrimary)), level(10, target(checkoutSecondary)), level(15, target(ana))),
                1,
                true,
                now,
                now,
            )
        val sreLead = listOf(admin, lee).first { it.id != onCall.onCallFor(srePrimary.id, now) }
        val srePolicy =
            EscalationPolicy(
                Ids.new(),
                sre.id,
                "Default",
                "",
                listOf(level(10, target(srePrimary)), level(15, target(sreLead))),
                0,
                true,
                now,
                now,
            )
        listOf(checkoutPolicy, srePolicy).forEach { escalationPolicies.save(it, null) }
        overrides.save(
            ScheduleOverride(
                Ids.new(),
                checkoutPrimary.id,
                listOf(checkout.id),
                lee.id,
                now.plus(Duration.ofDays(2)),
                now.plus(Duration.ofDays(4)),
                "Sam is at a conference",
                ana.id,
                now,
            ),
        )

        val titles =
            listOf(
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
        val rnd = Random(42)
        var number = 0L
        val history =
            (0 until 46)
                .map { i ->
                    val (title, team) = titles[i % titles.size]
                    val sev = Severity.entries[listOf(0, 1, 1, 2, 2, 2, 3, 3, 4)[rnd.nextInt(9)]]
                    val start = now.minus(Duration.ofHours(rnd.nextLong(6, 24 * 60)))
                    Triple(title, team, sev) to start
                }.sortedBy { it.second }
        for ((t, start) in history) {
            val (title, team, sev) = t
            number = incidents.nextNumber()
            val discovered = start.plus(Duration.ofMinutes(rnd.nextLong(1, 25)))
            val reported = discovered.plus(Duration.ofMinutes(rnd.nextLong(1, 10)))
            val ack = reported.plus(Duration.ofMinutes(rnd.nextLong(1, 15)))
            val resolved = ack.plus(Duration.ofMinutes(rnd.nextLong(10, 480)))
            val required = sev.atLeast(if (team.projectId == checkout.projectId) Severity.SEV3 else Severity.SEV2)
            val published = required && rnd.nextInt(3) > 0
            val inc =
                Incident(
                    id = Ids.new(),
                    number = number,
                    key = IncidentKey("INC", number).toString(),
                    title = title,
                    description = "Customers reported problems. The on-call engineer confirmed the impact with dashboards.",
                    severity = sev,
                    status = IncidentStatus.CLOSED,
                    teamIds = listOf(team.id),
                    commanderId = ana.id,
                    impactStartedAt = start,
                    impactEndedAt = resolved,
                    discoveredAt = discovered,
                    reportedAt = reported,
                    acknowledgedAt = ack,
                    resolvedAt = resolved,
                    postmortemRequired = required,
                    postmortemDueAt = if (required) resolved.plus(Duration.ofDays(7)) else null,
                    postmortem =
                        if (published) {
                            Postmortem(
                                PostmortemStatus.PUBLISHED,
                                "The service was degraded for some customers.",
                                "Some requests failed.",
                                "A configuration change removed capacity.",
                                "An alert fired.",
                                "We rolled back the change.",
                                "Add a canary stage.",
                                listOf(ActionItem("Add a canary stage to the deploy pipeline", "Ana Responder")),
                                actorAna,
                                resolved,
                            )
                        } else {
                            null
                        },
                    createdBy = actorAna,
                    createdAt = reported,
                    updatedAt = resolved,
                )
            incidents.save(inc, null)
            timeline.append(
                ActivityEntry(Ids.new(), Subject.incident(inc.id), reported, ActivityKind.STATUS, actorAna, "Incident declared as $sev."),
            )
            timeline.append(
                ActivityEntry(
                    Ids.new(),
                    Subject.incident(inc.id),
                    resolved,
                    ActivityKind.STATUS,
                    actorAna,
                    "Status changed from MONITORING to RESOLVED.",
                ),
            )
        }

        // Current incident with a rich timeline.
        number = incidents.nextNumber()
        val start = now.minus(Duration.ofMinutes(52))
        val alert =
            Alert(
                id = Ids.new(),
                fingerprint =
                    alertFingerprint(
                        "prometheus",
                        "CheckoutHighErrorRate",
                        listOf(checkout.id),
                        mapOf("service" to "checkout-api"),
                    ),
                source = "prometheus",
                title = "CheckoutHighErrorRate: 5xx ratio above 5% for 5m",
                description = "checkout-api 5xx ratio is 12.4%",
                severity = Severity.SEV1,
                status = AlertStatus.ACKNOWLEDGED,
                teamIds = listOf(checkout.id),
                labels = mapOf("service" to "checkout-api", "region" to "eu-west-1", "severity" to "critical"),
                firstSeenAt = start.plus(Duration.ofMinutes(3)),
                lastSeenAt = now.minus(Duration.ofMinutes(2)),
                count = 17,
                acknowledgedBy = actorAna,
            )
        val current =
            Incident(
                id = Ids.new(),
                number = number,
                key = IncidentKey("INC", number).toString(),
                title = "Checkout API returns HTTP 502 for card payments",
                description = "About 12% of card payments fail with HTTP 502 since 14:05 UTC. PayPal and wallet payments are not affected.",
                severity = Severity.SEV1,
                status = IncidentStatus.IDENTIFIED,
                teamIds = listOf(checkout.id, sre.id),
                commanderId = ana.id,
                impactStartedAt = start,
                discoveredAt = start.plus(Duration.ofMinutes(3)),
                reportedAt = start.plus(Duration.ofMinutes(6)),
                acknowledgedAt = start.plus(Duration.ofMinutes(9)),
                postmortemRequired = true,
                alertIds = listOf(alert.id),
                labels = mapOf("service" to "checkout-api", "region" to "eu-west-1"),
                resolutionNotes =
                    "We rolled back checkout-api to v2024.11.3. " +
                        "The connection pool limit to the card processor was restored to 200. " +
                        "Error rate went back to 0.1% within 4 minutes.",
                createdBy = Actor.system,
                createdAt = start.plus(Duration.ofMinutes(6)),
                updatedAt = now.minus(Duration.ofMinutes(5)),
            )
        incidents.save(current, null)
        alerts.save(alert.copy(incidentId = current.id), null)
        val paged = alert.firstSeenAt
        escalations.save(
            Escalation(
                alert.id,
                checkout.id,
                checkoutPolicy.id,
                EscalationStatus.ACKNOWLEDGED,
                1,
                0,
                null,
                listOf(
                    EscalationPage(paged, 1, 0, listOfNotNull(onCall.onCallFor(checkoutPrimary.id, paged))),
                    EscalationPage(paged.plus(Duration.ofMinutes(5)), 2, 0, listOfNotNull(onCall.onCallFor(checkoutSecondary.id, paged))),
                ),
                paged,
                start.plus(Duration.ofMinutes(9)),
            ),
            null,
        )
        val tl =
            listOf(
                3L to (ActivityKind.ALERT to (Actor.system to "Alert from prometheus: CheckoutHighErrorRate: 5xx ratio above 5% for 5m")),
                6L to (ActivityKind.STATUS to (Actor.system to "Incident declared as SEV1 with status INVESTIGATING.")),
                7L to
                    (
                        ActivityKind.AGENT to
                            (Actor.Agent(INTERNAL_AGENT_ID, "Mayday agent") to "Mayday agent started automatically: Analyze.")
                    ),
                9L to (ActivityKind.NOTE to (actorAna to "I am incident commander. Joining the bridge.")),
                14L to
                    (
                        ActivityKind.AGENT to
                            (
                                agent to
                                    "Summary: checkout-api returns 502 for card payments only.\nEvidence: errors started 2 minutes after deploy v2024.11.4; upstream 'card-processor' connection pool is exhausted (pool_wait_seconds p99 = 30s).\nProbable cause: the deploy reduced the pool size from 200 to 20.\nNext steps: roll back checkout-api to v2024.11.3."
                            )
                    ),
                19L to (ActivityKind.STATUS to (actorAna to "Status changed from INVESTIGATING to IDENTIFIED.")),
                23L to (ActivityKind.NOTE to (actorAna to "Rollback to v2024.11.3 started.")),
                31L to (ActivityKind.NOTE to (Actor.User(sam.id, sam.name) to "Error rate is at 0.1%. Monitoring.")),
            )
        tl.forEach { (m, v) ->
            timeline.append(
                ActivityEntry(
                    Ids.new(),
                    Subject.incident(current.id),
                    start.plus(Duration.ofMinutes(m)),
                    v.first,
                    v.second.first,
                    v.second.second,
                ),
            )
        }

        // Open alerts without incidents.
        listOf(
            Triple("KafkaDiskUsageHigh: broker-3 disk above 80%", sre, Severity.SEV3),
            Triple("IdentityTokenLatency: p99 above 800ms", identityTeam, Severity.SEV4),
            Triple("BillingJobRetries: retries above threshold", billing, Severity.SEV3),
        ).forEachIndexed { i, (title, team, sev) ->
            val at = now.minus(Duration.ofMinutes(15L + i * 23))
            val open =
                Alert(
                    Ids.new(),
                    alertFingerprint("prometheus", title, listOf(team.id), emptyMap()),
                    "prometheus",
                    title,
                    severity = sev,
                    teamIds = listOf(team.id),
                    firstSeenAt = at,
                    lastSeenAt = now.minus(Duration.ofMinutes(1)),
                    count = 3L + i,
                )
            alerts.save(open, null)
            if (team.id == sre.id) {
                escalations.save(
                    Escalation(
                        open.id,
                        sre.id,
                        srePolicy.id,
                        EscalationStatus.ACTIVE,
                        1,
                        0,
                        at.plus(Duration.ofMinutes(25)),
                        listOf(
                            EscalationPage(at, 1, 0, listOfNotNull(onCall.onCallFor(srePrimary.id, at))),
                            EscalationPage(at.plus(Duration.ofMinutes(10)), 2, 0, listOf(sreLead.id)),
                        ),
                        at,
                        at.plus(Duration.ofMinutes(10)),
                    ),
                    null,
                )
            }
        }
        teams.size
    }

    companion object {
        const val ADMIN_EMAIL = "admin@example.com"
    }
}
