package mayday.shared.domain.secondary.inmemory

import mayday.ComponentTest
import mayday.agents.domain.model.Agent
import mayday.agents.domain.model.AgentAction
import mayday.agents.domain.model.AgentKind
import mayday.agents.domain.model.AgentRun
import mayday.agents.domain.model.RunStatus
import mayday.agents.domain.model.RunTrigger
import mayday.agents.domain.model.SubjectKind
import mayday.organization.domain.model.Team
import mayday.organization.domain.model.TeamRole
import mayday.organization.domain.model.User
import mayday.shared.domain.model.Actor
import mayday.shared.domain.model.Ids
import mayday.shared.domain.secondary.StoreContract
import mayday.suspendTest
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import java.nio.file.Files
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals

@ComponentTest
class JournaledMemoryStoreContractTest : StoreContract() {
    companion object {
        @JvmStatic
        @DynamicPropertySource
        fun journal(registry: DynamicPropertyRegistry) = registry.add("mayday.data-dir") { Files.createTempDirectory("mayday").toString() }
    }

    @Test
    fun `data survives a restart`() =
        suspendTest {
            val dir = Files.createTempDirectory("mayday")
            val first = MemoryStore(dir)
            val n1 = first.incidents.nextNumber()
            first.teams.save(Team(Ids.new(), "x", "X", createdAt = java.time.Instant.now()))
            first.close()
            val second = MemoryStore(dir)
            assertEquals("X", second.teams.byAlertLabel("x")!!.name)
            assertEquals(n1 + 1, second.incidents.nextNumber())
            second.close()
        }

    @Test
    fun `an administrator disables agents while another one deletes their team, and a restart keeps the agents as they are`() =
        suspendTest {
            val dir = Files.createTempDirectory("mayday")
            val now = Instant.now()
            val before =
                MemoryStore(dir).use { store ->
                    repeat(10) {
                        val team = Team(Ids.new(), "x", "X", createdAt = now).also { store.teams.save(it) }.id
                        val bots =
                            List(200) {
                                Agent(
                                    Ids.new(),
                                    "Bot",
                                    kind = AgentKind.INTERNAL,
                                    actions = setOf(AgentAction.ANALYZE),
                                    teams = mapOf(team to TeamRole.MEMBER),
                                    createdAt = now,
                                    updatedAt = now,
                                )
                            }
                        bots.forEach { store.agents.save(it) }
                        race(bots.map { a -> { store.agents.save(a.copy(enabled = false)) } }) { store.teams.delete(team) }
                    }
                    store.agents.list()
                }
            MemoryStore(dir).use { store ->
                assertEquals(emptyList(), store.agents.list() - before.toSet())
            }
        }

    @Test
    fun `an override that an earlier journal keeps with its teams still loads`() =
        suspendTest {
            val dir = Files.createTempDirectory("mayday")
            val (one, many, schedule, team, person) = List(5) { Ids.new() }
            val rest =
                """"scheduleId":"$schedule","userId":"$person","startsAt":"2026-01-05T09:00:00Z","endsAt":"2026-01-06T09:00:00Z",""" +
                    """"reason":"sick","createdBy":"$person","createdAt":"2026-01-05T08:00:00Z""""
            Files.write(
                dir.resolve("mayday.journal"),
                listOf(
                    """{"c":"schedule_overrides","id":"$one","v":{"id":"$one","teamId":"$team",$rest}}""",
                    """{"c":"schedule_overrides","id":"$many","v":{"id":"$many","teamIds":["$team"],$rest}}""",
                ),
            )
            MemoryStore(dir).use { store ->
                for (id in listOf(one, many)) {
                    val o = store.overrides.get(id)!!
                    assertEquals(schedule, o.scheduleId)
                    assertEquals(person, o.userId)
                    assertEquals(Instant.parse("2026-01-06T09:00:00Z"), o.endsAt)
                }
            }
        }

    @Test
    fun `after an upgrade an administrator disables a user whose externalId an earlier version also gave to another user`() =
        suspendTest {
            val dir = Files.createTempDirectory("mayday")
            val before = User(Ids.new(), "ana@example.com", "Ana", scimExternalId = "entra-1", createdAt = Instant.EPOCH)
            val renamed = User(Ids.new(), "ana.bell@example.com", "Ana Bell", scimExternalId = "entra-2", createdAt = Instant.EPOCH)
            MemoryStore(dir).run {
                users.save(before)
                users.save(renamed)
                close()
            }
            val journal = dir.resolve("mayday.journal")
            Files.writeString(journal, Files.readString(journal).replace("entra-2", "entra-1"))
            val upgraded = MemoryStore(dir)
            assertEquals("entra-1", upgraded.users.get(renamed.id)!!.scimExternalId)
            upgraded.users.save(upgraded.users.get(renamed.id)!!.copy(disabled = true))
            assertEquals(true, upgraded.users.get(renamed.id)!!.disabled)
            upgraded.close()
        }

    @Test
    fun `Mayday restarts and a run keeps the time of its last report`() =
        suspendTest {
            val dir = Files.createTempDirectory("mayday")
            val now = Instant.parse("2026-01-01T12:00:00Z")
            val run =
                AgentRun(
                    Ids.new(),
                    Ids.new(),
                    "Analyst",
                    AgentAction.ANALYZE,
                    SubjectKind.INCIDENT,
                    Ids.new(),
                    "INC-1",
                    status = RunStatus.RUNNING,
                    trigger = RunTrigger.MANUAL,
                    requestedBy = Actor.system,
                    createdAt = now,
                    startedAt = now,
                    lastReportAt = now.plusSeconds(1200),
                )
            MemoryStore(dir).apply { runs.save(run, null) }.close()
            val second = MemoryStore(dir)
            assertEquals(now.plusSeconds(1200), second.runs.get(run.id)!!.lastReportAt)
            second.close()
        }
}
