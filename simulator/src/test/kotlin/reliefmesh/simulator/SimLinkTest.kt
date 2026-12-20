package reliefmesh.simulator

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import reliefmesh.engine.record.Location
import reliefmesh.engine.record.RecordId
import reliefmesh.engine.record.RescueRequest
import kotlin.random.Random

class SimLinkTest {
    private val here = Location.ofDegrees(14.5995, 120.9842)

    /** Creates one rescue request on [phone] and returns its id. */
    private fun SimPhone.writeRescue(): RecordId {
        val record = RescueRequest.create(replica.author, here, 2, needs = listOf("water"))
        replica.writeLocal(record)
        return record.id
    }

    private fun SimPhone.ids(): Set<RecordId> = replica.records.map { it.id }.toSet()

    @Test
    fun `records cross a link after the latency and both phones converge`() {
        val scheduler = Scheduler()
        val alice = SimPhone(1, scheduler.clock)
        val bob = SimPhone(2, scheduler.clock)
        val aliceRecord = alice.writeRescue()
        val bobRecord = bob.writeRescue()

        SimLink(scheduler, alice, bob, Latency.constant(25)).start()

        // Hello takes 25 ms each way; each side's records arrive 50 ms in.
        scheduler.runUntil(49)
        assertEquals(setOf(bobRecord), bob.ids())
        assertEquals(setOf(aliceRecord), alice.ids())

        scheduler.runUntil(50)
        assertEquals(setOf(aliceRecord, bobRecord), alice.ids())
        assertEquals(setOf(aliceRecord, bobRecord), bob.ids())
    }

    @Test
    fun `messages keep their order even when a later message has a shorter latency`() {
        val scheduler = Scheduler()
        val alice = SimPhone(1, scheduler.clock)
        val bob = SimPhone(2, scheduler.clock)
        alice.writeRescue()
        bob.writeRescue()

        // Alice's Hello is slow (50 ms); every other message is fast (1 ms).
        // Without the FIFO rule, Alice's records would overtake her Hello and
        // Bob would reject them with "Records before Hello".
        var calls = 0
        val link = SimLink(scheduler, alice, bob, Latency { if (calls++ == 0) 50L else 1L })
        link.start()
        scheduler.runUntil(1_000)

        assertTrue(link.isOpen, "a reordered message would have closed the link")
        assertEquals(alice.ids(), bob.ids())
    }

    @Test
    fun `closing the link drops messages still in flight`() {
        val scheduler = Scheduler()
        val alice = SimPhone(1, scheduler.clock)
        val bob = SimPhone(2, scheduler.clock)
        val aliceRecord = alice.writeRescue()
        val bobRecord = bob.writeRescue()

        val link = SimLink(scheduler, alice, bob, Latency.constant(10))
        link.start()
        scheduler.runUntil(5) // Hello is still in flight
        link.close()
        scheduler.runUntil(1_000)

        assertFalse(link.isOpen)
        assertEquals(setOf(aliceRecord), alice.ids())
        assertEquals(setOf(bobRecord), bob.ids())
    }

    @Test
    fun `the same seed gives the same event trace and the same final state`() {
        val first = runMesh(seed = 7)
        val second = runMesh(seed = 7)
        val other = runMesh(seed = 8)

        assertEquals(first, second)
        assertFalse(first == other, "different seeds should give different runs")
    }

    /**
     * Four phones, each with one record, linked in a ring plus one chord. Every
     * pair meets twice, one meeting after the other, as phones do when they
     * pass each other more than once. One meeting per pair is not enough: a
     * record can reach a phone after its only meeting with the others ended.
     * Each link has seeded random latency. Returns every event as "time:pending"
     * and the final record ids of each phone.
     */
    private fun runMesh(seed: Long): List<String> {
        val scheduler = Scheduler()
        val random = Random(seed)
        val phones = (1..4).map { SimPhone(it, scheduler.clock) }
        val written = phones.map { it.writeRescue() }.toSet()
        val pairs = listOf(0 to 1, 1 to 2, 2 to 3, 3 to 0, 0 to 2)

        val trace = mutableListOf<String>()
        repeat(2) {
            val links = pairs.map { (a, b) ->
                SimLink(scheduler, phones[a], phones[b], Latency { random.nextLong(1, 40) })
            }
            links.forEach { it.start() }
            while (scheduler.runNext()) {
                trace += "${scheduler.nowMillis}:${scheduler.pendingCount}"
            }
        }
        phones.forEach { phone ->
            assertEquals(written, phone.ids(), "every phone should hold every record")
            trace += "final ${phone.number}: ${phone.ids().map { it.toString() }.sorted()}"
        }
        return trace
    }
}
