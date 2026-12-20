package reliefmesh.engine.sync

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import reliefmesh.engine.clock.FakeClock
import reliefmesh.engine.clock.HybridLogicalClock
import reliefmesh.engine.record.Location
import reliefmesh.engine.record.MissingPerson
import reliefmesh.engine.record.Priority
import reliefmesh.engine.record.RecordCodec
import reliefmesh.engine.record.RescueRequest
import reliefmesh.engine.record.RescueStatus
import reliefmesh.engine.record.ResourceKind
import reliefmesh.engine.record.ResourcePoint
import reliefmesh.engine.version.VersionVector

/** Example-based tests for the sync conversation, one rule per test. */
class SyncSessionTest {
    private val clock = FakeClock(1_800_000_000_000)
    private val phoneA = Replica(HybridLogicalClock(clock, "pA"))
    private val phoneB = Replica(HybridLogicalClock(clock, "pB"))
    private val here = Location.ofDegrees(14.5995, 120.9842)

    private fun sos(on: Replica, people: Int = 2) =
        RescueRequest.create(on.clock, here, people).also { on.writeLocal(it) }

    private fun person(on: Replica, name: String) =
        MissingPerson.create(on.clock, name, here).also { on.writeLocal(it) }

    @Test
    fun `two phones end up with each other's records`() {
        val a1 = sos(phoneA)
        val b1 = person(phoneB, "Maria")

        val link = InMemoryLink.sync(phoneA, phoneB)

        assertTrue(link.sessionA.isComplete && link.sessionB.isComplete)
        assertEquals(listOf(a1.id, b1.id).sorted(), phoneA.records.map { it.id })
        assertEquals(phoneA.records.toList(), phoneB.records.toList())
        assertEquals(phoneA.summary, phoneB.summary)
    }

    @Test
    fun `a second sync sends nothing`() {
        sos(phoneA)
        person(phoneB, "Maria")
        InMemoryLink.sync(phoneA, phoneB)

        val again = InMemoryLink.sync(phoneA, phoneB)

        assertEquals(0, again.sessionA.recordsSent + again.sessionB.recordsSent)
    }

    @Test
    fun `after one edit, only that record is sent`() {
        repeat(10) { sos(phoneA) }
        InMemoryLink.sync(phoneA, phoneB)

        clock.advance(1_000)
        val target = phoneA.records.elementAt(4) as RescueRequest
        phoneA.writeLocal(target.copy(status = target.status.set(RescueStatus.RESOLVED, phoneA.clock)))
        val link = InMemoryLink.sync(phoneA, phoneB)

        assertEquals(1, link.sessionA.recordsSent)
        assertEquals(RescueStatus.RESOLVED, (phoneB[target.id] as RescueRequest).status.value)
    }

    @Test
    fun `SOS records are sent before normal ones, even if created later`() {
        repeat(5) { person(phoneA, "Person $it") }
        repeat(2) { sos(phoneA) }

        val link = InMemoryLink.sync(phoneA, phoneB)

        val sentByA = link.sent.filterIsInstance<SyncMessage.Records>()
            .flatMap { it.records }
            .map { RecordCodec.decode(it.bytes).priority }
        assertEquals(List(2) { Priority.SOS } + List(5) { Priority.NORMAL }, sentByA)
    }

    @Test
    fun `a dropped connection keeps what arrived but does not advance the summary`() {
        repeat(3) { sos(phoneA) }
        val link = InMemoryLink(phoneA, phoneB)

        link.run(maxDeliveries = 3) // Hello, Hello, Records... then the link drops before Done

        assertEquals(3, phoneB.records.size) // records that arrived are kept
        assertNull(phoneB.summary["pA"]) // but B does not claim to have seen pA's edits
        assertFalse(link.sessionB.isComplete)
    }

    @Test
    fun `after a dropped connection the next sync finishes the job`() {
        repeat(3) { sos(phoneA) }
        InMemoryLink(phoneA, phoneB).run(maxDeliveries = 2) // only the Hellos got through

        InMemoryLink.sync(phoneA, phoneB)

        assertEquals(phoneA.records.toList(), phoneB.records.toList())
        assertEquals(phoneA.summary, phoneB.summary)
    }

    @Test
    fun `a record from a clock far in the future is rejected and the summary stays put`() {
        val farFuture = Replica(HybridLogicalClock(FakeClock(clock.timeMillis + 2 * 3_600_000), "pF"))
        sos(farFuture)

        val link = InMemoryLink.sync(farFuture, phoneB)

        assertEquals(1, link.sessionB.recordsRejected)
        assertTrue(phoneB.records.isEmpty())
        assertEquals(VersionVector.EMPTY, phoneB.summary)
    }

    @Test
    fun `big syncs are split into messages of at most 32 KB`() {
        repeat(400) { i ->
            val r = ResourcePoint.create(phoneA.clock, ResourceKind.FOOD, "Kitchen $i with a long name", here)
            phoneA.writeLocal(r)
        }

        val link = InMemoryLink.sync(phoneA, phoneB)

        assertEquals(400, phoneB.records.size)
        assertTrue(link.sent.filterIsInstance<SyncMessage.Records>().size > 1, "expected several batches")
        assertTrue(link.sentSizes.all { it <= SyncMessageCodec.MAX_MESSAGE_BYTES }, "sizes: ${link.sentSizes}")
    }

    @Test
    fun `protocol violations are refused`() {
        val session = SyncSession(phoneA) { }
        assertThrows<SyncProtocolException> { session.onMessage(SyncMessageCodec.encode(SyncMessage.Done)) }
        assertThrows<SyncProtocolException> { session.onMessage(byteArrayOf(9, 9, 9)) }
    }

    @Test
    fun `writeLocal refuses a record this phone did not edit`() {
        val fromA = RescueRequest.create(phoneA.clock, here, 1)
        assertThrows<IllegalArgumentException> { phoneB.writeLocal(fromA) }
    }
}
