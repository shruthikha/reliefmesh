package reliefmesh.engine.record

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import reliefmesh.engine.clock.FakeClock

/** Example-based tests for record behaviour. */
class RecordTest {
    private val clock = FakeClock(1_800_000_000_000)
    private val phoneA = phoneAuthor(0, clock)
    private val phoneB = phoneAuthor(1, clock)
    private val home = Location.ofDegrees(14.5995, 120.9842)
    private val shelter = Location.ofDegrees(14.6091, 121.0223)

    @Test
    fun `edits to different fields on two phones are both kept`() {
        val maria = MissingPerson.create(phoneA, "Maria Lopez", home, age = 34)
        clock.advance(10)

        val onA = maria.withStatus(PersonStatus.FOUND_SAFE, phoneA)
        val onB = maria.withLastSeen(shelter, phoneB)

        val merged = onA.merge(onB)
        assertEquals(PersonStatus.FOUND_SAFE, merged.status.value)
        assertEquals(shelter, merged.lastSeen.value)
        assertEquals(merged, onB.merge(onA))
    }

    @Test
    fun `needs added on two phones are both kept`() {
        val sos = RescueRequest.create(phoneA, home, peopleCount = 3, needs = listOf("water"))

        val onA = sos.withNeed("insulin", phoneA)
        val onB = sos.withNeed("stretcher", phoneB)

        assertEquals(setOf("insulin", "stretcher", "water"), onA.merge(onB).needs.elements)
    }

    @Test
    fun `rescue requests are SOS, everything else is normal`() {
        assertEquals(Priority.SOS, RescueRequest.create(phoneA, home, 1).priority)
        assertEquals(Priority.NORMAL, MissingPerson.create(phoneA, "Maria", home).priority)
        assertEquals(Priority.NORMAL, ResourcePoint.create(phoneA, ResourceKind.FOOD, "Kitchen", home).priority)
    }

    @Test
    fun `the record id is the creation timestamp and names the creator`() {
        val sos = RescueRequest.create(phoneB, home, 1)
        assertEquals(phoneB.nodeId, sos.id.creator)
        assertEquals(sos.id.createdAt, sos.status.timestamp)
    }

    @Test
    fun `records created one after another get different ids`() {
        val first = RescueRequest.create(phoneA, home, 1)
        val second = RescueRequest.create(phoneA, home, 1)
        assertTrue(first.id != second.id)
    }

    @Test
    fun `merging two different records is refused`() {
        val first = RescueRequest.create(phoneA, home, 1)
        val second = RescueRequest.create(phoneA, home, 1)
        assertThrows<RecordMismatchException> { first.merge(second) }
    }

    @Test
    fun `merging two record types with the same id is refused`() {
        val sos = RescueRequest.create(phoneA, home, 1)
        val forged = MissingPerson.create(phoneAuthor(0, FakeClock(1_800_000_000_000)), "X", home)
        assertEquals(sos.id, forged.id) // same timestamp, crafted on purpose

        assertThrows<RecordMismatchException> { sos.mergeWith(forged) }
    }

    @Test
    fun `location keeps micro-degree precision and rejects impossible values`() {
        assertEquals(Location(14_599_500, 120_984_200), home)
        assertThrows<IllegalArgumentException> { Location.ofDegrees(91.0, 0.0) }
    }
}
