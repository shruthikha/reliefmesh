package reliefmesh.engine.sync

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import reliefmesh.engine.clock.FakeClock
import reliefmesh.engine.record.Location
import reliefmesh.engine.record.MissingPerson
import reliefmesh.engine.record.Priority
import reliefmesh.engine.record.RecordCodec
import reliefmesh.engine.record.RescueRequest
import reliefmesh.engine.record.RescueStatus
import reliefmesh.engine.record.ResourceKind
import reliefmesh.engine.record.ResourcePoint
import reliefmesh.engine.testAuthor
import reliefmesh.engine.version.VersionVector

/** Example-based tests for the sync conversation, one rule per test. */
class SyncSessionTest {
    private val clock = FakeClock(1_800_000_000_000)
    private val phoneA = Replica(testAuthor(1, clock))
    private val phoneB = Replica(testAuthor(2, clock))
    private val here = Location.ofDegrees(14.5995, 120.9842)

    private fun sos(on: Replica, people: Int = 2) =
        RescueRequest.create(on.author, here, people).also { on.writeLocal(it) }

    private fun person(on: Replica, name: String) =
        MissingPerson.create(on.author, name, here).also { on.writeLocal(it) }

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
        phoneA.writeLocal(target.withStatus(RescueStatus.RESOLVED, phoneA.author))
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
    fun `SOS records travel in their own message, tagged for the send queue`() {
        repeat(5) { person(phoneA, "Person $it") }
        repeat(2) { sos(phoneA) }

        val link = InMemoryLink.sync(phoneA, phoneB)

        // Hello and Done are CONTROL; each Records message has one priority, SOS first.
        val records = mutableListOf<Pair<SendPriority, List<Priority>>>()
        link.sent.forEachIndexed { i, message ->
            val priority = link.sentPriorities[i]
            if (message is SyncMessage.Records) {
                records += priority to message.records.map { RecordCodec.decode(it.bytes).priority }
            } else {
                assertEquals(SendPriority.CONTROL, priority, "$message")
            }
        }
        assertEquals(
            listOf(
                SendPriority.SOS to List(2) { Priority.SOS },
                SendPriority.NORMAL to List(5) { Priority.NORMAL },
            ),
            records,
        )
    }

    @Test
    fun `a dropped connection keeps what arrived but does not advance the summary`() {
        repeat(3) { sos(phoneA) }
        val link = InMemoryLink(phoneA, phoneB)

        link.run(maxDeliveries = 3) // Hello, Hello, Records... then the link drops before Done

        assertEquals(3, phoneB.records.size) // records that arrived are kept
        assertNull(phoneB.summary[phoneA.nodeId]) // but B does not claim to have seen A's edits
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
        val farFuture = Replica(testAuthor(9, FakeClock(clock.timeMillis + 2 * 3_600_000)))
        sos(farFuture)

        val link = InMemoryLink.sync(farFuture, phoneB)

        assertEquals(1, link.sessionB.recordsRejected)
        assertTrue(phoneB.records.isEmpty())
        assertEquals(VersionVector.EMPTY, phoneB.summary)
    }

    @Test
    fun `big syncs are split into messages of at most 32 KB`() {
        repeat(400) { i ->
            phoneA.writeLocal(ResourcePoint.create(phoneA.author, ResourceKind.FOOD, "Kitchen $i with a long name", here))
        }

        val link = InMemoryLink.sync(phoneA, phoneB)

        assertEquals(400, phoneB.records.size)
        assertTrue(link.sent.filterIsInstance<SyncMessage.Records>().size > 1, "expected several batches")
        assertTrue(link.sentSizes.all { it <= SyncMessageCodec.MAX_MESSAGE_BYTES }, "sizes: ${link.sentSizes}")
    }

    @Test
    fun `protocol violations are refused`() {
        val session = SyncSession(phoneA) { _, _ -> }
        assertThrows<SyncProtocolException> { session.onMessage(SyncMessageCodec.encode(SyncMessage.Done)) }
        assertThrows<SyncProtocolException> { session.onMessage(byteArrayOf(9, 9, 9)) }
    }

    @Test
    fun `writeLocal refuses a record this phone did not edit`() {
        val fromA = RescueRequest.create(phoneA.author, here, 1)
        assertThrows<IllegalArgumentException> { phoneB.writeLocal(fromA) }
    }

    // ---- signatures over the link (ADR-008) ---------------------------------

    @Test
    fun `writeLocal refuses an unsigned edit`() {
        val sos = sos(phoneA)
        val unsigned = sos.copy(status = sos.status.set(RescueStatus.RESOLVED, phoneA.clock))
        assertThrows<IllegalArgumentException> { phoneA.writeLocal(unsigned) }
    }

    @Test
    fun `keys travel with records, so a phone can check edits from phones it never met`() {
        val phoneC = Replica(testAuthor(3, clock))
        sos(phoneA)

        InMemoryLink.sync(phoneA, phoneB) // B gets A's record and A's key
        InMemoryLink.sync(phoneB, phoneC) // C never meets A, but gets both from B

        assertEquals(1, phoneC.records.size)
        assertTrue(phoneA.nodeId in phoneC.keys)
    }

    @Test
    fun `a forged record sent over a link is rejected and the summary stays put`() {
        // Mallory's phone sends a record that claims Alice's status edit, but
        // the bytes were changed after signing.
        val sos = sos(phoneA)
        val tampered = sos.copy(peopleCount = sos.peopleCount.copy(value = 40))
        val mallory = SyncSession(phoneB) { _, _ -> }
        mallory.onMessage(SyncMessageCodec.encode(SyncMessage.Hello(VersionVector.of(sos.id.createdAt))))
        mallory.onMessage(
            SyncMessageCodec.encode(
                SyncMessage.Records(listOf(EncodedRecord(RecordCodec.encode(tampered))), listOf(phoneA.author.identity.publicKey)),
            ),
        )
        mallory.onMessage(SyncMessageCodec.encode(SyncMessage.Done))

        assertEquals(1, mallory.recordsRejected)
        assertTrue(phoneB.records.isEmpty())
        assertEquals(VersionVector.EMPTY, phoneB.summary)
        assertEquals(0, phoneB.changeCount, "a rejected record teaches nothing")
    }

    @Test
    fun `the change count grows with new records and newer edits, not with copies`() {
        val sos = sos(phoneA)
        person(phoneA, "Maria")
        assertEquals(2, phoneA.changeCount, "two local writes")

        InMemoryLink.sync(phoneA, phoneB)
        assertEquals(2, phoneB.changeCount, "two new records")
        assertEquals(2, phoneA.changeCount, "A learned nothing")

        clock.advance(1_000)
        phoneA.writeLocal(sos.withStatus(RescueStatus.RESOLVED, phoneA.author))
        InMemoryLink.sync(phoneA, phoneB)
        assertEquals(3, phoneB.changeCount, "one newer edit")

        // The same record again, as a resend after a dropped link would bring it.
        val copy = phoneA[sos.id]!!
        assertTrue(phoneB.receiveRemote(RecordCodec.encode(copy)))
        assertEquals(3, phoneB.changeCount, "a copy of what B holds is not news")
    }
}
