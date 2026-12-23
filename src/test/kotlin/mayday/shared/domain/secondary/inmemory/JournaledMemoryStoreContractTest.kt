package mayday.shared.domain.secondary.inmemory

import mayday.ComponentTest
import mayday.agents.domain.model.AgentAction
import mayday.agents.domain.model.AgentRun
import mayday.agents.domain.model.RunStatus
import mayday.agents.domain.model.RunTrigger
import mayday.agents.domain.model.SubjectKind
import mayday.organization.domain.model.Team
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
