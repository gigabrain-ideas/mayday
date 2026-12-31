package mayday.shared.domain.secondary.postgres

import mayday.ComponentTest
import mayday.alerting.domain.model.AlertFilter
import mayday.alerting.domain.model.AlertStatus
import mayday.alerting.domain.secondary.AlertRepository
import mayday.history.domain.model.ActivityKind
import mayday.history.domain.model.Subject
import mayday.history.domain.model.SubjectType
import mayday.history.domain.secondary.ActivityRepository
import mayday.incidents.domain.model.IncidentFilter
import mayday.incidents.domain.model.IncidentStatus
import mayday.incidents.domain.secondary.IncidentRepository
import mayday.oncall.domain.model.PeriodUnit
import mayday.oncall.domain.model.ScheduleRotation
import mayday.oncall.domain.secondary.ScheduleRepository
import mayday.organization.domain.model.OrgRole
import mayday.organization.domain.model.Team
import mayday.organization.domain.model.User
import mayday.organization.domain.secondary.TeamRepository
import mayday.organization.domain.secondary.UserRepository
import mayday.shared.application.demo.Demo
import mayday.shared.domain.model.Actor
import mayday.shared.domain.model.Ids
import mayday.shared.domain.secondary.StoreContract
import mayday.shared.infrastructure.testcontainers.PostgresTest
import mayday.suspendTest
import org.flywaydb.core.Flyway
import org.springframework.beans.factory.annotation.Autowired
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import javax.sql.DataSource
import kotlin.test.Test
import kotlin.test.assertEquals

@ComponentTest
@PostgresTest
class PostgresStoreContractTest
    @Autowired
    constructor(
        private val flyway: Flyway,
        private val dataSource: DataSource,
        private val scheduleRepository: ScheduleRepository,
        private val alertRepository: AlertRepository,
        private val incidentRepository: IncidentRepository,
        private val activityRepository: ActivityRepository,
        private val teamRepository: TeamRepository,
        private val userRepository: UserRepository,
    ) : StoreContract() {
        @Test
        fun `an open alert saved before many teams is still found by its team and fingerprint`() =
            suspendTest {
                cleanSchema()
                Flyway
                    .configure()
                    .configuration(flyway.configuration)
                    .target("2")
                    .load()
                    .migrate()
                val (team, alert) = List(2) { Ids.new() }
                dataSource.connection.use { c ->
                    c.createStatement().use { s ->
                        s.execute("insert into teams values ('$team', 'checkout', 'Checkout', null, '', now())")
                        s.execute(
                            "insert into alerts (id, fingerprint, source, title, description, severity, status, team_id, first_seen_at, last_seen_at, count, version) values ('$alert', 'disk', 'prometheus', 'Disk full', '', 'SEV3', 'FIRING', '$team', now(), now(), 1, 1)",
                        )
                    }
                }
                flyway.migrate()
                assertEquals(alert, alertRepository.latestByFingerprint(listOf(team), "disk")?.id)
            }

        @Test
        fun `a schedule saved before rotations keeps its rotation, period and participants`() =
            suspendTest {
                cleanSchema()
                Flyway
                    .configure()
                    .configuration(flyway.configuration)
                    .target("5")
                    .load()
                    .migrate()
                val (team, user, schedule) = List(3) { Ids.new() }
                val start = Instant.parse("2026-01-05T09:00:00Z")
                dataSource.connection.use { c ->
                    c.createStatement().use { s ->
                        s.execute("insert into teams values ('$team', 'checkout', 'Checkout', null, '', now())")
                        s.execute(
                            "insert into users (id, email, name, org_role, disabled, created_at, allow_agent_admin) values ('$user', 'u@example.com', 'u', 'MEMBER', false, now(), false)",
                        )
                        s.execute(
                            "insert into schedules (id, name, time_zone, rotation_start, shift_length, shift_unit, description, created_at, updated_at, version) values ('$schedule', 'Primary', 'UTC', '$start', 2, 'DAYS', '', now(), now(), 1)",
                        )
                        s.execute("insert into schedule_teams values ('$schedule', '$team', 0)")
                        s.execute("insert into schedule_participants values ('$schedule', 0, '$user')")
                    }
                }
                flyway.migrate()
                assertEquals(
                    listOf(ScheduleRotation("", start, 2, PeriodUnit.DAYS, listOf(user))),
                    scheduleRepository.get(schedule)!!.rotations,
                )
            }

        @Test
        fun `the load test starts with a history that Mayday reads like its own`() =
            suspendTest {
                val teams = listOf("checkout", "sre").map { Team(Ids.new(), it, it, createdAt = Instant.EPOCH) }
                teams.forEach { teamRepository.save(it) }
                val admin = User(Ids.new(), Demo.ADMIN_EMAIL, "Alex Admin", OrgRole.ADMIN, createdAt = Instant.EPOCH)
                userRepository.save(admin)
                dataSource.connection.use { c ->
                    c.createStatement().use { s ->
                        s.execute("set seed.alerts = 40; set seed.incidents = 6")
                        s.execute(Files.readString(Path.of("load/seed.sql")))
                        s.execute("reset seed.alerts; reset seed.incidents")
                    }
                }

                assertEquals(40, alertRepository.count(AlertFilter(statuses = setOf(AlertStatus.RESOLVED))))
                val alert = alertRepository.list(AlertFilter(query = "History alert 40 "), null, 10).items.single()
                assertEquals(mapOf("service" to "svc-40", "region" to "eu-west-1"), alert.labels)
                assertEquals(alert, alertRepository.latestByFingerprint(alert.teamIds, alert.fingerprint), "a repeated signal finds it")
                assertEquals(
                    listOf(ActivityKind.ALERT, ActivityKind.RESOLUTION),
                    activityRepository.list(Subject(SubjectType.ALERT, alert.id)).map { it.kind },
                )

                val incidents = incidentRepository.list(IncidentFilter(), null, 10).items
                assertEquals((6 downTo 1).map { "History incident $it degraded svc-$it" }, incidents.map { it.title })
                assertEquals(setOf(IncidentStatus.CLOSED), incidents.map { it.status }.toSet())
                assertEquals(teams.map { it.id }.toSet(), incidents.flatMap { it.teamIds }.toSet())
                assertEquals(
                    (1..5).map { "Synthetic timeline note $it" to admin.id },
                    activityRepository.list(Subject(SubjectType.INCIDENT, incidents.first().id)).map { it.text to it.actor.id },
                )
                assertEquals(incidents.first().number + 1, incidentRepository.nextNumber(), "new incidents continue the numbers")
            }

        @Test
        fun `history written before actors had their own table still says who did what`() =
            suspendTest {
                cleanSchema()
                Flyway
                    .configure()
                    .configuration(flyway.configuration)
                    .target("12")
                    .load()
                    .migrate()
                val (ana, agent, open, closed) = List(4) { Ids.new() }
                dataSource.connection.use { c ->
                    c.createStatement().use { s ->
                        s.execute(
                            "insert into users (id, email, name, org_role, disabled, created_at, allow_agent_admin) values ('$ana', 'ana@example.com', 'Ana', 'MEMBER', false, now(), false)",
                        )
                        s.execute(
                            "insert into agents (id, name, description, kind, delivery, secret_sealed, role, enabled, instructions, created_at, updated_at) values ('$agent', 'Triage', '', 'INTERNAL', 'PUSH', '', 'MEMBER', true, '', now(), now())",
                        )
                        val alert =
                            "id, fingerprint, source, title, description, severity, status, team_key, first_seen_at, last_seen_at, count, version"
                        s
                            .execute(
                                "insert into alerts ($alert) values ('$open', 'a', 'x', 'Open', '', 'SEV3', 'FIRING', 't', now(), now(), 1, 1)",
                            )
                        s.execute(
                            "insert into alerts ($alert, acknowledged_by_kind, acknowledged_by_agent_id, acknowledged_by_on_behalf_of, resolved_by_kind, resolved_by_ref, resolved_by_name) values ('$closed', 'b', 'x', 'Closed', '', 'SEV3', 'RESOLVED', 't', now(), now(), 1, 1, 'AGENT', '$agent', '$ana', 'INTEGRATION', 'alertmanager', 'Alertmanager')",
                        )
                        val entry =
                            "insert into activity (id, subject_type, subject_id, at, kind, text, actor_kind, actor_user_id, actor_agent_id, actor_ref, actor_name) values"
                        s.execute("$entry ('${Ids.new()}', 'ALERT', '$closed', now(), 'NOTE', '1', 'USER', '$ana', null, null, null)")
                        s
                            .execute(
                                "$entry ('${Ids.new()}', 'ALERT', '$closed', now() + interval '1 s', 'NOTE', '2', 'AGENT', null, '$agent', null, null)",
                            )
                        s
                            .execute(
                                "$entry ('${Ids.new()}', 'ALERT', '$closed', now() + interval '2 s', 'NOTE', '3', 'SYSTEM', null, null, 'system', 'Mayday')",
                            )
                    }
                }
                flyway.migrate()

                assertEquals(null to null, alertRepository.get(open)!!.let { it.acknowledgedBy to it.resolvedBy })
                assertEquals(
                    Actor.Agent(agent, "Triage", ana) to Actor.Integration("alertmanager", "Alertmanager"),
                    alertRepository.get(closed)!!.let { it.acknowledgedBy to it.resolvedBy },
                )
                assertEquals(
                    listOf(Actor.User(ana, "Ana"), Actor.Agent(agent, "Triage"), Actor.system),
                    activityRepository.list(Subject(SubjectType.ALERT, closed)).map { it.actor },
                )
            }

        /** Only this test drops and rebuilds its own schema; the application keeps Flyway clean disabled. */
        private fun cleanSchema() =
            Flyway
                .configure()
                .configuration(flyway.configuration)
                .cleanDisabled(false)
                .load()
                .clean()
    }
