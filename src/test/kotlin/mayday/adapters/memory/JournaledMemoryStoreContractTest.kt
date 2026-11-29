package mayday.adapters.memory

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import mayday.ports
import mayday.shared.domain.model.Ids
import mayday.shared.ports.secondary.StoreContract
import mayday.suspendTest

class JournaledMemoryStoreContractTest : StoreContract() {
    override fun newPorts() = MemoryStore(Files.createTempDirectory("mayday")).ports()

    @Test
    fun `data survives a restart`() = suspendTest {
        val dir = Files.createTempDirectory("mayday")
        val first = MemoryStore(dir)
        val n1 = first.incidents.nextNumber()
        first.teams.save(mayday.directory.domain.model.Team(Ids.new(), "x", "X", createdAt = java.time.Instant.now()))
        first.close()
        val second = MemoryStore(dir)
        assertEquals("X", second.teams.bySlug("x")!!.name)
        assertEquals(n1 + 1, second.incidents.nextNumber())
        second.close()
    }
}
