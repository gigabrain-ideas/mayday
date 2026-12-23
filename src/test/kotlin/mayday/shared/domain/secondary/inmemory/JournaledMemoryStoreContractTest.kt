package mayday.shared.domain.secondary.inmemory

import mayday.ComponentTest
import mayday.organization.domain.model.Team
import mayday.organization.domain.model.User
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
}
