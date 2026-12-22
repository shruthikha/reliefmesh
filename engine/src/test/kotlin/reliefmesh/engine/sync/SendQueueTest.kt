package reliefmesh.engine.sync

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import reliefmesh.engine.sync.SendPriority.CONTROL
import reliefmesh.engine.sync.SendPriority.NORMAL
import reliefmesh.engine.sync.SendPriority.SOS
import kotlin.random.Random

class SendQueueTest {
    private val queue = SendQueue<String>()

    /** Messages are tagged with a readable name so tests can compare the order. */
    private fun SendQueue<String>.add(lane: String, name: String, priority: SendPriority) =
        add(lane, name.encodeToByteArray(), priority)

    private fun SendQueue<String>.drain(): List<String> =
        generateSequence { poll() }.map { it.message.decodeToString() }.toList()

    @Test
    fun `an empty queue gives nothing`() {
        assertNull(queue.poll())
        assertTrue(queue.isEmpty())
    }

    @Test
    fun `one lane is first in, first out, whatever the priorities`() {
        queue.add("bob", "records-normal", NORMAL)
        queue.add("bob", "records-sos", SOS)
        queue.add("bob", "done", CONTROL)

        assertEquals(listOf("records-normal", "records-sos", "done"), queue.drain())
    }

    @Test
    fun `an SOS for one peer overtakes a normal backlog for another`() {
        queue.add("bob", "bob-1", NORMAL)
        queue.add("bob", "bob-2", NORMAL)
        queue.add("bob", "bob-3", NORMAL)
        queue.add("carol", "carol-sos", SOS)

        assertEquals(listOf("carol-sos", "bob-1", "bob-2", "bob-3"), queue.drain())
    }

    @Test
    fun `control beats SOS, SOS beats normal, and ties go to the older message`() {
        queue.add("a", "a-normal", NORMAL)
        queue.add("b", "b-sos", SOS)
        queue.add("c", "c-normal", NORMAL)
        queue.add("d", "d-sos", SOS)
        queue.add("e", "e-hello", CONTROL)

        assertEquals(listOf("e-hello", "b-sos", "d-sos", "a-normal", "c-normal"), queue.drain())
    }

    @Test
    fun `dropping a lane removes only its messages`() {
        queue.add("bob", "bob-1", NORMAL)
        queue.add("bob", "bob-2", SOS)
        queue.add("carol", "carol-1", NORMAL)

        assertEquals(2, queue.dropLane("bob"))
        assertEquals(1, queue.size)
        assertEquals(listOf("carol-1"), queue.drain())
        assertEquals(0, queue.dropLane("nobody"))
    }

    @Test
    fun `random use keeps every lane in order and loses or duplicates nothing`() {
        // Property check over many seeded histories: whatever the mix of adds and
        // polls, each lane comes out in the order it went in, nothing is lost or
        // duplicated, and every poll picks a head no other head beats.
        repeat(200) { seed ->
            val random = Random(seed)
            val q = SendQueue<Int>()
            val added = mutableMapOf<Int, MutableList<Int>>()
            val polled = mutableMapOf<Int, MutableList<Int>>()
            val heads = mutableMapOf<Int, ArrayDeque<Pair<Int, SendPriority>>>()
            var id = 0
            repeat(300) {
                if (random.nextInt(3) < 2) {
                    val lane = random.nextInt(5)
                    val priority = SendPriority.entries.random(random)
                    q.add(lane, byteArrayOf(id.toByte(), (id shr 8).toByte()), priority)
                    added.getOrPut(lane) { mutableListOf() } += id
                    heads.getOrPut(lane) { ArrayDeque() }.addLast(id to priority)
                    id++
                } else {
                    val next = q.poll() ?: return@repeat
                    val msgId = (next.message[0].toInt() and 0xFF) or ((next.message[1].toInt() and 0xFF) shl 8)
                    val best = heads.values.filter { it.isNotEmpty() }.minOf { it.first().second }
                    assertEquals(best, next.priority, "seed $seed: a more urgent head was waiting")
                    assertEquals(msgId, heads.getValue(next.lane).removeFirst().first, "seed $seed: lane out of order")
                    polled.getOrPut(next.lane) { mutableListOf() } += msgId
                }
            }
            generateSequence { q.poll() }.forEach { next ->
                val msgId = (next.message[0].toInt() and 0xFF) or ((next.message[1].toInt() and 0xFF) shl 8)
                polled.getOrPut(next.lane) { mutableListOf() } += msgId
            }
            assertEquals(added, polled, "seed $seed")
        }
    }
}
