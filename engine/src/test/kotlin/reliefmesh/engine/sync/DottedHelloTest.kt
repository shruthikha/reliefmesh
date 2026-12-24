package reliefmesh.engine.sync

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoBuf
import kotlinx.serialization.protobuf.ProtoNumber
import kotlinx.serialization.serializer
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import reliefmesh.engine.clock.FakeClock
import reliefmesh.engine.clock.HlcTimestamp
import reliefmesh.engine.record.Location
import reliefmesh.engine.record.RecordCodec
import reliefmesh.engine.record.RescueRequest
import reliefmesh.engine.testAuthor
import reliefmesh.engine.version.VersionVector

/** The Hello as it was before ADR-021: only the summary. Used to check both directions of the wire format. */
@Serializable
private sealed class OldSyncMessage {
    @Serializable
    @SerialName("hello")
    class Hello(@ProtoNumber(1) val summary: VersionVector) : OldSyncMessage()
}

/** Example-based tests for dots in Hello (ADR-021): wire format, size limit, and what they save. */
class DottedHelloTest {
    private val clock = FakeClock(1_800_000_000_000)
    private val phoneA = Replica(testAuthor(1, clock))
    private val phoneB = Replica(testAuthor(2, clock))
    private val here = Location.ofDegrees(14.5995, 120.9842)
    private val old = serializer<OldSyncMessage>()

    private fun sos(on: Replica) = RescueRequest.create(on.author, here, 2).also { on.writeLocal(it) }

    /** B receives all of A's records, but no Done: it holds them without promising them. */
    private fun handAllRecordsWithoutDone() {
        for (record in phoneA.records) {
            phoneB.learnKeys(phoneA.keysFor(record))
            assertTrue(phoneB.receiveRemote(RecordCodec.encode(record)))
        }
    }

    @Test
    fun `an old Hello, without dots, still decodes, with no dots`() {
        repeat(3) { sos(phoneA) }
        val bytes = ProtoBuf.encodeToByteArray(old, OldSyncMessage.Hello(phoneA.summary))

        val hello = SyncMessageCodec.decode(bytes) as SyncMessage.Hello

        assertEquals(phoneA.summary, hello.summary)
        assertEquals(emptyList<HlcTimestamp>(), hello.dots)
    }

    @Test
    fun `a Hello without dots encodes to exactly the old bytes`() {
        repeat(3) { sos(phoneA) }

        assertArrayEquals(
            ProtoBuf.encodeToByteArray(old, OldSyncMessage.Hello(phoneA.summary)),
            SyncMessageCodec.encode(SyncMessage.Hello(phoneA.summary)),
        )
    }

    @Test
    fun `an old phone reads a Hello with dots and ignores the dots`() {
        repeat(3) { sos(phoneA) }
        handAllRecordsWithoutDone()
        val bytes = SyncMessageCodec.encode(SyncMessage.Hello(phoneB.summary, phoneB.dots()))

        val hello = ProtoBuf.decodeFromByteArray(old, bytes) as OldSyncMessage.Hello

        assertEquals(phoneB.summary, hello.summary)
    }

    @Test
    fun `after a dropped sync, the next one does not send again what arrived`() {
        repeat(5) { sos(phoneA) }
        InMemoryLink(phoneA, phoneB).run(maxDeliveries = 3) // Hello, Hello, Records; Done is lost
        assertEquals(5, phoneB.dots().size) // held, not promised: each record is one dot

        val link = InMemoryLink.sync(phoneA, phoneB)

        assertEquals(0, link.sessionA.recordsSent)
        assertEquals(phoneA.records.toList(), phoneB.records.toList())
        assertEquals(phoneA.summary, phoneB.summary) // Done now arrived, so B promises them
        assertEquals(emptyList<HlcTimestamp>(), phoneB.dots())
    }

    @Test
    fun `dots that do not fit are left out, newest kept, and the sync still completes`() {
        repeat(2_000) { sos(phoneA) }
        handAllRecordsWithoutDone()
        val dots = phoneB.dots()
        assertEquals(2_000, dots.size)
        assertTrue(SyncMessageCodec.encode(SyncMessage.Hello(phoneB.summary, dots)).size > SyncMessageCodec.MAX_MESSAGE_BYTES)

        val hello = SyncMessage.Hello.fitting(phoneB.summary, dots)
        val kept = hello.dots.size
        assertTrue(SyncMessageCodec.encode(hello).size <= SyncMessageCodec.MAX_MESSAGE_BYTES)
        assertTrue(kept in 1 until dots.size, "kept $kept")
        assertEquals(dots.take(kept), hello.dots) // the newest, in order
        assertTrue(dots.zipWithNext().all { (a, b) -> a > b }, "dots are newest first")
        // One more dot would not have fit: as many as possible are kept.
        assertTrue(SyncMessageCodec.encode(SyncMessage.Hello(phoneB.summary, dots.take(kept + 1))).size > SyncMessageCodec.MAX_MESSAGE_BYTES)

        val link = InMemoryLink.sync(phoneA, phoneB)

        // Records listed are skipped; the ones left out are sent again: extra bytes, nothing lost.
        assertEquals(2_000 - kept, link.sessionA.recordsSent)
        assertTrue(link.sentSizes.all { it <= SyncMessageCodec.MAX_MESSAGE_BYTES }, "sizes: ${link.sentSizes.max()}")
        assertEquals(phoneA.records.toList(), phoneB.records.toList())
        assertEquals(phoneA.summary, phoneB.summary)
    }

    @Test
    fun `a Hello stays within 32 KB with 250 writers and thousands of dots`() {
        // The benchmark's largest shape: 250 writers in the summary, 20 unpromised edits each.
        val writers = (1..250).map { "writer$it-node" }
        val summary = VersionVector.of(writers.map { HlcTimestamp(1_800_000_000_000, 0, it) })
        val dots = writers.flatMap { w -> (1..20).map { HlcTimestamp(1_800_000_001_000 + it * 37L, it % 3, w) } }.sortedDescending()

        val hello = SyncMessage.Hello.fitting(summary, dots)

        assertTrue(SyncMessageCodec.encode(hello).size <= SyncMessageCodec.MAX_MESSAGE_BYTES)
        assertEquals(summary, hello.summary)
        assertTrue(hello.dots.size in 1 until dots.size, "kept ${hello.dots.size} of ${dots.size}")
        assertEquals(dots.take(hello.dots.size), hello.dots)
    }

    @Test
    fun `if even one dot does not fit, the Hello carries the summary alone`() {
        repeat(3) { sos(phoneA) }
        handAllRecordsWithoutDone()
        val summaryOnly = SyncMessageCodec.encode(SyncMessage.Hello(phoneB.summary)).size

        val hello = SyncMessage.Hello.fitting(phoneB.summary, phoneB.dots(), maxBytes = summaryOnly)

        assertEquals(phoneB.summary, hello.summary)
        assertEquals(emptyList<HlcTimestamp>(), hello.dots)
    }

    @Test
    fun `dots are a hint and never become part of the summary`() {
        repeat(3) { sos(phoneA) }
        handAllRecordsWithoutDone()
        val before = phoneB.summary

        // B syncs with a third phone that has nothing; Done arrives, B adopts only that phone's summary.
        InMemoryLink.sync(phoneB, Replica(testAuthor(3, clock)))

        assertEquals(before, phoneB.summary)
        assertEquals(3, phoneB.dots().size)
    }
}
