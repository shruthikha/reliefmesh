package reliefmesh.engine.sync

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoBuf
import kotlinx.serialization.protobuf.ProtoNumber
import kotlinx.serialization.serializer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import reliefmesh.engine.clock.FakeClock
import reliefmesh.engine.clock.HlcTimestamp
import reliefmesh.engine.record.Location
import reliefmesh.engine.record.RescueRequest
import reliefmesh.engine.testAuthor
import reliefmesh.engine.version.VersionVector

/** The Hello as it was before ADR-022: summary and dots only. */
@Serializable
private sealed class PreDeltaSyncMessage {
    @Serializable
    @SerialName("hello")
    class Hello(
        @ProtoNumber(1) val summary: VersionVector,
        @ProtoNumber(2) val dots: List<HlcTimestamp> = emptyList(),
    ) : PreDeltaSyncMessage()
}

/** Example-based tests for Hello deltas (ADR-022). */
class HelloDeltaTest {
    private val clock = FakeClock(1_800_000_000_000)
    private val here = Location.ofDegrees(14.5995, 120.9842)
    private val phones = (1..5).map { Replica(testAuthor(it.toLong(), clock)) }
    private val a = phones[0]
    private val b = phones[1]
    private val c = phones[2]

    private fun sos(on: Replica) = RescueRequest.create(on.author, here, 2).also { on.writeLocal(it) }

    /** One sync on a contact, with every message held until a test delivers it. */
    private inner class Wire(private val contactA: Contact, private val contactB: Contact) {
        val toA = ArrayDeque<ByteArray>()
        val toB = ArrayDeque<ByteArray>()
        val sessionA = SyncSession(a, contact = contactA) { bytes, _ -> toB.addLast(bytes) }
        val sessionB = SyncSession(b, contact = contactB) { bytes, _ -> toA.addLast(bytes) }

        fun start() = apply {
            sessionA.start()
            sessionB.start()
        }

        fun deliverToA() = sessionA.onMessage(toA.removeFirst())
        fun deliverToB() = sessionB.onMessage(toB.removeFirst())
        fun next(queue: ArrayDeque<ByteArray>): SyncMessage = SyncMessageCodec.decode(queue.first())

        fun finish() {
            while (toA.isNotEmpty() || toB.isNotEmpty()) {
                if (toB.isNotEmpty()) deliverToB()
                if (toA.isNotEmpty()) deliverToA()
            }
        }
    }

    @Test
    fun `a full Hello sent on request repeats the original state, not newer news`() {
        // Some history, so summaries have several entries and a delta is smaller than a full Hello.
        for (p in phones) sos(p)
        for (p in phones.drop(3)) {
            InMemoryLink.sync(p, a)
            InMemoryLink.sync(p, b)
        }
        val contactA = Contact()
        val contactB = Contact()
        Wire(contactA, contactB).start().finish() // sync 1: full Hellos, applied both ways

        // Sync 2 is cut after B applied A's Hello but before B's Done reached A:
        // B holds A's Hello 2, while A only knows that B applied Hello 1.
        Wire(contactA, contactB).start().apply {
            deliverToB() // A's Hello 2: B applies it and answers with Done
            deliverToA() // B's Hello 2: A applies it and answers with Done
            deliverToB() // A's Done; B's Done to A is lost in the cut
        }

        // Sync 3: A's delta builds on Hello 1, which B no longer holds.
        val sync3 = Wire(contactA, contactB).start()
        assertEquals(1, (sync3.next(sync3.toB) as SyncMessage.Hello).base)
        sync3.deliverToA() // B's Hello: A sends its records and Done to B
        // Meanwhile A learns a new record from C, and its summary now promises it.
        val news = sos(c)
        InMemoryLink.sync(a, c)
        assertTrue(news.version.entries.all { a.summary.covers(it) })
        sync3.deliverToB() // A's delta: B cannot rebuild it and asks for the full Hello
        assertEquals(SyncMessage.NeedFullHello, sync3.next(sync3.toA))
        while (sync3.toB.isNotEmpty()) sync3.deliverToB() // A's records and Done arrive before the full Hello
        sync3.deliverToA() // NeedFullHello: A resends Hello 3 in full
        sync3.finish()

        assertTrue(sync3.sessionA.isComplete && sync3.sessionB.isComplete)
        // B adopted A's summary from the start of sync 3. It must not promise the news it never got.
        assertTrue(b[news.id] == null)
        assertFalse(news.version.entries.all { b.summary.covers(it) }, "B promises a record it does not hold")
        // And the next sync on the contact brings it.
        Wire(contactA, contactB).start().finish()
        assertNotNull(b[news.id])
    }

    @Test
    fun `a session without a contact asks for a full Hello when given a delta`() {
        sos(a)
        val sent = mutableListOf<SyncMessage>()
        val session = SyncSession(a) { bytes, _ -> sent += SyncMessageCodec.decode(bytes) }
        session.start()

        session.onMessage(SyncMessageCodec.encode(SyncMessage.Hello(VersionVector.EMPTY, seq = 4, base = 3)))

        assertEquals(SyncMessage.NeedFullHello, sent.last())
    }

    @Test
    fun `a Hello outside a contact has no sequence number`() {
        sos(a)
        val sent = mutableListOf<ByteArray>()
        SyncSession(a) { bytes, _ -> sent += bytes }.start()

        val hello = SyncMessageCodec.decode(sent.single()) as SyncMessage.Hello
        assertEquals(0, hello.seq)
        assertEquals(0, hello.base)
    }

    @Test
    fun `a phone from before ADR-022 reads a full Hello with a sequence number`() {
        sos(a)
        val contact = Contact()
        val hello = contact.hello(a.summary, a.dots()).message
        assertTrue(hello.seq == 1 && hello.base == 0)

        val read = ProtoBuf.decodeFromByteArray(serializer<PreDeltaSyncMessage>(), SyncMessageCodec.encode(hello)) as PreDeltaSyncMessage.Hello

        assertEquals(a.summary, read.summary)
        assertEquals(hello.dots, read.dots)
    }

    @Test
    fun `follow-up syncs on a contact send deltas, and end where full Hellos would`() {
        for (p in phones) sos(p)
        for (p in phones.drop(2)) InMemoryLink.sync(p, a)
        val contactA = Contact()
        val contactB = Contact()
        val sizes = mutableListOf<Int>()
        repeat(3) { round ->
            if (round > 0) sos(a)
            Wire(contactA, contactB).start().apply {
                sizes += toB.first().size
                finish()
            }
        }

        assertTrue(sizes[1] < sizes[0] && sizes[2] < sizes[0], "follow-up Hellos are smaller: $sizes")
        assertEquals(a.records.toList(), b.records.toList())
        assertEquals(a.summary, b.summary)
    }
}
