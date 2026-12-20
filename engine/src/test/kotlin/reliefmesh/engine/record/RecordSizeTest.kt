package reliefmesh.engine.record

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import reliefmesh.engine.clock.FakeClock
import reliefmesh.engine.testAuthor

/**
 * Measures encoded sizes against the 2 KB target (CLAUDE.md, ADR-008) and
 * prints a small report. Uses realistic values: 12-character phone ids derived
 * from keys, 64-byte signatures and 2027-era millisecond timestamps.
 */
class RecordSizeTest {
    private val clock = FakeClock(1_800_000_000_000)
    private val phone = testAuthor(42, clock)
    private val location = Location.ofDegrees(-33.8688, 151.2093)
    private val limit = RecordCodec.MAX_RECORD_BYTES

    @Test
    fun `typical records are below 1 KB`() {
        val sos = RescueRequest.create(phone, location, 4, "2nd floor, back window", listOf("insulin", "stretcher"))
        val person = MissingPerson.create(phone, "Maria Lopez", location, 34, "red jacket, walks with a cane")
        val resource = ResourcePoint.create(phone, ResourceKind.WATER, "St. Mary's school gym", location, listOf("water", "blankets"))

        report("typical RescueRequest", RecordCodec.sizeOf(sos))
        report("typical MissingPerson", RecordCodec.sizeOf(person))
        report("typical ResourcePoint", RecordCodec.sizeOf(resource))
        assertTrue(listOf(sos, person, resource).all { RecordCodec.sizeOf(it) < 1024 })
    }

    @Test
    fun `long text still fits - 60 char name, 280 char description`() {
        val person = MissingPerson.create(phone, "N".repeat(60), location, 34, "d".repeat(280))
        report("MissingPerson, long text", RecordCodec.sizeOf(person))
        assertTrue(RecordCodec.sizeOf(person) < limit)
    }

    @Test
    fun `every field edited by a different phone still fits`() {
        var sos = RescueRequest.create(phone, location, 4, "x".repeat(140), listOf("insulin", "stretcher", "water"))
        val others = (1L..5L).map { testAuthor(100 + it, clock) }
        others.forEach { other ->
            clock.advance(1_000)
            sos = sos.withStatus(RescueStatus.IN_PROGRESS, other)
                .withPeopleCount(5, other)
                .withNeed("food", other)
        }
        report("RescueRequest, many editors", RecordCodec.sizeOf(sos))
        assertTrue(RecordCodec.sizeOf(sos) < limit)
    }

    /**
     * The tombstone question from ADR-004, now with signed removes: how many
     * times can a need be added and removed before a typical SOS passes 2 KB?
     */
    @Test
    fun `tombstone growth - add and remove cycles until 2 KB`() {
        var sos = RescueRequest.create(phone, location, 4, "2nd floor, back window", listOf("water"))
        val start = RecordCodec.sizeOf(sos)
        var cycles = 0
        while (RecordCodec.sizeOf(sos) <= limit) {
            clock.advance(60_000)
            sos = sos.withNeed("insulin", phone).withoutNeed("insulin", phone)
            cycles++
        }
        val perTombstone = (RecordCodec.sizeOf(sos) - start) / cycles.toDouble()
        report("SOS before cycles", start)
        println("  -> exceeds $limit B after $cycles add/remove cycles (~${"%.1f".format(perTombstone)} B per tombstone)")
        assertTrue(cycles >= 10, "a typical SOS should survive at least 10 add/remove cycles, got $cycles")
    }

    private fun report(label: String, bytes: Int) {
        println("  SIZE %-28s %4d B  (%2d%% of %d B)".format(label, bytes, bytes * 100 / limit, limit))
    }
}
