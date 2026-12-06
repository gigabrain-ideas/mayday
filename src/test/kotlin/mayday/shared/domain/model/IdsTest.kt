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
    fun `a blank optional id is no id`() {
        assertEquals(null, Ids.ofOrNull(" ", "team id"))
    }
}
