package mayday.shared.domain.secondary.postgres

import mayday.ComponentTest
import mayday.alerting.domain.secondary.AlertRepository
import mayday.oncall.domain.model.PeriodUnit
import mayday.oncall.domain.model.ScheduleRotation
import mayday.oncall.domain.secondary.ScheduleRepository
import mayday.shared.domain.model.Ids
import mayday.shared.domain.secondary.StoreContract
import mayday.shared.infrastructure.testcontainers.PostgresTest
import mayday.suspendTest
import org.flywaydb.core.Flyway
import org.junit.jupiter.api.BeforeEach
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.cache.CacheManager
import org.springframework.test.annotation.DirtiesContext
import java.time.Instant
import javax.sql.DataSource
import kotlin.test.Test
import kotlin.test.assertEquals

/** One context for the class: each test starts on emptied tables, restarted sequences and empty caches. */
@ComponentTest
@PostgresTest
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class PostgresStoreContractTest
    @Autowired
    constructor(
        private val flyway: Flyway,
        private val caches: CacheManager,
        private val dataSource: DataSource,
        private val scheduleRepository: ScheduleRepository,
        private val alertRepository: AlertRepository,
    ) : StoreContract() {
        @BeforeEach
        fun emptyDatabase() {
            dataSource.connection.use { c ->
                c.createStatement().use { s ->
                    val tables = ArrayList<String>()
                    s.executeQuery(TABLES).use { while (it.next()) tables += it.getString(1) }
                    val sequences = ArrayList<String>()
                    s.executeQuery(SEQUENCES).use { while (it.next()) sequences += it.getString(1) }
                    s.execute("truncate ${tables.joinToString()} restart identity cascade")
                    sequences.forEach { s.execute("alter sequence $it restart") }
                }
            }
            caches.cacheNames.forEach { caches.getCache(it)?.invalidate() }
        }

        @Test
        fun `an open alert saved before many teams is still found by its team and fingerprint`() =
            suspendTest {
                flyway.clean()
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
                flyway.clean()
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

        private companion object {
            const val TABLES =
                "select quote_ident(table_name) from information_schema.tables " +
                    "where table_schema = current_schema() and table_type = 'BASE TABLE' and table_name <> 'flyway_schema_history'"
            const val SEQUENCES =
                "select quote_ident(sequence_name) from information_schema.sequences where sequence_schema = current_schema()"
        }
    }
