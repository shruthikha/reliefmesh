package reliefmesh.engine.sync

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import reliefmesh.engine.clock.FakeClock
import reliefmesh.engine.record.Location
import reliefmesh.engine.record.MissingPerson
import reliefmesh.engine.record.RecordCodec
import reliefmesh.engine.record.RescueRequest
import reliefmesh.engine.record.ResourceKind
import reliefmesh.engine.record.ResourcePoint
import reliefmesh.engine.testAuthor
import reliefmesh.engine.version.VersionVector
import kotlin.random.Random

/** The fork-join split of receiving (ADR-014): checks may run in any order, results apply in message order. */
class WorkersTest {
    private val here = Location.ofDegrees(14.5995, 120.9842)

    /** Runs the tasks in a seeded random order, but returns the results in input order, as a thread pool would. */
    private class ScrambledWorkers(seed: Int) : Workers {
        private val random = Random(seed)
        var tasksRun = 0

        override fun <T, R> map(items: List<T>, task: (T) -> R): List<R> {
            val results = arrayOfNulls<Any?>(items.size)
            for (i in items.indices.shuffled(random)) {
                results[i] = task(items[i])
                tasksRun++
            }
            @Suppress("UNCHECKED_CAST")
            return results.toList() as List<R>
        }
    }

    /**
     * One Records message with a bit of everything: three record types, two
     * versions of the same record (old one after the new one), a duplicate, a
     * forged record and bytes that are not a record at all.
     */
    private fun mixedMessage(): SyncMessage.Records {
        val sender = Replica(testAuthor(1, FakeClock(1_800_000_000_000)))
        val author = sender.author
        val records = mutableListOf<ByteArray>()
        repeat(5) { i ->
            val sos = RescueRequest.create(author, here, i + 1)
            val edited = sos.withNeed("water", author).withNeed("insulin", author)
            records += RecordCodec.encode(edited)
            records += RecordCodec.encode(sos) // older copy, arrives later
            records += RecordCodec.encode(MissingPerson.create(author, "Person $i", here))
            records += RecordCodec.encode(ResourcePoint.create(author, ResourceKind.FOOD, "Kitchen $i", here))
        }
        records += records[2] // a duplicate
        val forged = RescueRequest.create(author, here, 2).let { it.copy(peopleCount = it.peopleCount.copy(value = 40)) }
        records += RecordCodec.encode(forged)
        records += byteArrayOf(1, 2, 3) // not a record
        return SyncMessage.Records(records.map { EncodedRecord(it) }, listOf(author.identity.publicKey))
    }

    /** A fresh receiver that takes [message] through a whole conversation using [workers]. */
    private fun receive(message: SyncMessage.Records, workers: Workers): Pair<Replica, SyncSession> {
        val receiver = Replica(testAuthor(2, FakeClock(1_800_000_000_000)))
        val session = SyncSession(receiver, workers) { _, _ -> }
        session.onMessage(SyncMessageCodec.encode(SyncMessage.Hello(VersionVector.EMPTY)))
        session.onMessage(SyncMessageCodec.encode(message))
        session.onMessage(SyncMessageCodec.encode(SyncMessage.Done))
        return receiver to session
    }

    private fun Replica.snapshot(): List<String> =
        records.map { RecordCodec.encode(it).contentToString() } + "summary $summary"

    @Test
    fun `checks run in any order give exactly the same replica as checking one by one`() {
        val message = mixedMessage()
        val (expected, expectedSession) = receive(message, Workers.SEQUENTIAL)
        assertEquals(2, expectedSession.recordsRejected, "the forged record and the junk bytes")

        repeat(50) { seed ->
            val workers = ScrambledWorkers(seed)
            val (actual, session) = receive(message, workers)

            assertEquals(message.records.size, workers.tasksRun, "seed $seed: every record is checked once")
            assertEquals(expected.snapshot(), actual.snapshot(), "seed $seed")
            assertEquals(expectedSession.recordsReceived, session.recordsReceived, "seed $seed")
            assertEquals(expectedSession.recordsRejected, session.recordsRejected, "seed $seed")
        }
    }

    @Test
    fun `check is pure and rejects what receiveRemote rejects`() {
        val sender = Replica(testAuthor(1, FakeClock(1_800_000_000_000)))
        val receiver = Replica(testAuthor(2, FakeClock(1_800_000_000_000)))
        val sos = RescueRequest.create(sender.author, here, 2)
        val good = RecordCodec.encode(sos)
        val forged = RecordCodec.encode(sos.copy(peopleCount = sos.peopleCount.copy(value = 40)))

        assertNull(receiver.check(good), "unknown key: cannot be checked yet")
        receiver.learnKeys(listOf(sender.author.identity.publicKey))
        assertNotNull(receiver.check(good))
        assertNull(receiver.check(forged))
        assertNull(receiver.check(byteArrayOf(1, 2, 3)))
        assertTrue(receiver.records.isEmpty(), "check never writes")

        assertTrue(receiver.accept(receiver.check(good)!!))
        assertEquals(listOf(sos.id), receiver.records.map { it.id })
    }
}
