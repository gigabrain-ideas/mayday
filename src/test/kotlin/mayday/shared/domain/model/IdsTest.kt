package mayday.shared.domain.model

import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals

class IdsTest {
    @Test
    fun `a new id is a canonical version 7 uuid`() {
        val id = Ids.new()
        val uuid = UUID.fromString(id)
        assertEquals(id, uuid.toString())
        assertEquals(7, uuid.version())
        assertEquals(2, uuid.variant())
    }

    @Test
    fun `ids sort by creation time`() {
        val first = Ids.new()
        Thread.sleep(2)
        val second = Ids.new()
        assertEquals(listOf(first, second), listOf(second, first).sorted())
    }
}
