package mayday.shared.domain.model

import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class IdsTest {
    private fun millis(id: UUID) = id.mostSignificantBits ushr 16

    @Test
    fun `a new id is a version 7 uuid`() {
        val id = Ids.new()
        assertEquals(7, id.version())
        assertEquals(2, id.variant())
    }

    @Test
    fun `ids sort by creation time`() {
        val first = Ids.new()
        val second = generateSequence { Ids.new() }.first { millis(it) > millis(first) }
        assertEquals(listOf(first, second), listOf(second, first).sortedBy { it.toString() })
    }

    @Test
    fun `a bad id names the field and shows the expected format`() {
        val e = assertFailsWith<Invalid> { Ids.of("checkout", "team id") }
        assertTrue("team id" in e.message.orEmpty() && "UUID" in e.message.orEmpty(), e.message)
    }

    @Test
    fun `a shortened id is refused and never read as another id`() {
        assertFailsWith<Invalid> { Ids.of("1-1-1-1-1", "team id") }
        assertFailsWith<Invalid> { Ids.of("0190f1e2-7a3b-7c4d-8e5f-a1b2c3d4e5f", "team id") }
        val full = "0190f1e2-7a3b-7c4d-8e5f-0a1b2c3d4e5f"
        assertEquals(full, Ids.of(full, "team id").toString())
    }

    @Test
    fun `a blank optional id is no id`() {
        assertEquals(null, Ids.ofOrNull(" ", "team id"))
    }
}
