package reliefmesh.engine.record

import io.kotest.matchers.shouldBe
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import reliefmesh.engine.clock.FakeClock
import reliefmesh.engine.clock.HybridLogicalClock

/** Bytes in, bytes out: records must survive encoding exactly, with canonical bytes. */
class RecordCodecTest {
    private val phoneA = HybridLogicalClock(FakeClock(1_800_000_000_000), "pA")
    private val home = Location.ofDegrees(-33.8688, 151.2093) // southern hemisphere: negative latitude

    @Test
    fun `each record type survives a round trip and decodes to the right class`() {
        val records: List<Record> = listOf(
            RescueRequest.create(phoneA, home, 3, "on the roof", listOf("insulin")),
            MissingPerson.create(phoneA, "Maria Lopez", home, 34, "red jacket"),
            ResourcePoint.create(phoneA, ResourceKind.MEDICAL, "Clinic", home, listOf("bandages")),
        )
        for (record in records) {
            assertEquals(record, RecordCodec.decode(RecordCodec.encode(record)))
        }
    }

    @Test
    fun `garbage bytes are rejected`() {
        assertThrows<Exception> { RecordCodec.decode(byteArrayOf(1, 2, 3, 4, 5)) }
    }

    /** decode(encode(x)) == x for every reachable state, not just hand-picked ones. */
    @Test
    fun `random records survive a round trip`() = runBlocking<Unit> {
        checkAll(rescueRequests) { phones ->
            for (record in phones) RecordCodec.decode(RecordCodec.encode(record)) shouldBe record
        }
    }

    /**
     * Canonical bytes: two phones that merged in different orders hold equal
     * records, and those must encode to IDENTICAL bytes, or a signature made
     * on one phone would fail to verify on the other (step 1.8).
     */
    @Test
    fun `equal records encode to identical bytes whatever the merge order`() = runBlocking<Unit> {
        checkAll(rescueRequests) { (a, b, c) ->
            val leftFirst = RecordCodec.encode(a.merge(b).merge(c))
            val rightFirst = RecordCodec.encode(c.merge(b).merge(a))
            assertArrayEquals(leftFirst, rightFirst)
        }
    }
}
