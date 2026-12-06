package mayday.shared.domain.secondary.inmemory

import mayday.ComponentTest
import mayday.organization.domain.model.Team
import mayday.shared.domain.model.Ids
import mayday.shared.domain.secondary.StoreContract
import mayday.suspendTest
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import java.nio.file.Files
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
}
