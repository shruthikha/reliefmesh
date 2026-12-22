package reliefmesh.simulator

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import reliefmesh.engine.record.Location
import reliefmesh.engine.record.MissingPerson
import reliefmesh.engine.record.RecordId
import reliefmesh.engine.record.RescueRequest

/** The shared priority send queue in the simulator (design rule 6, ADR-013). */
class PrioritySendTest {
    private val here = Location.ofDegrees(14.5995, 120.9842)

    /** Slow enough that a 32 KB message keeps the radio busy for about 3 seconds. */
    private val slowRadio = Bandwidth.bytesPerSecond(10_000)

    private fun SimPhone.writeRescue(): RecordId {
        val record = RescueRequest.create(replica.author, here, 2, needs = listOf("water"))
        replica.writeLocal(record)
        return record.id
    }

    private fun SimPhone.writePerson(name: String): RecordId {
        val record = MissingPerson.create(replica.author, name, here)
        replica.writeLocal(record)
        return record.id
    }

    private fun SimPhone.has(id: RecordId?): Boolean = id != null && replica[id] != null

    @Test
    fun `bandwidth turns message size into sending time`() {
        assertEquals(1_000, Bandwidth.bytesPerSecond(1_000).transmitMillis(1_000))
        assertEquals(1, Bandwidth.bytesPerSecond(1_000).transmitMillis(1)) // rounded up
        assertEquals(0, Bandwidth.UNLIMITED.transmitMillis(32 * 1024))
    }

    @Test
    fun `one radio sends an SOS for one peer before a normal backlog queued for another`() {
        val scheduler = Scheduler()
        val hub = SimPhone(1, scheduler, slowRadio)
        val bob = SimPhone(2, scheduler, slowRadio)
        val carol = SimPhone(3, scheduler, slowRadio)
        val backlog = (1..100).map { hub.writePerson("Person $it") }

        // Bob needs the whole backlog: several full messages, queued at once.
        SimLink(scheduler, hub, bob, Latency.constant(10)).start()

        // One second in, while the radio is still busy with Bob's first message,
        // the hub writes an SOS and Carol comes into range.
        var sos: RecordId? = null
        scheduler.at(1_000) {
            sos = hub.writeRescue()
            SimLink(scheduler, hub, carol, Latency.constant(10)).start()
        }

        var sosAtCarol: Long? = null
        var backlogAtBob: Long? = null
        while (scheduler.runNext()) {
            if (sosAtCarol == null && carol.has(sos)) sosAtCarol = scheduler.nowMillis
            if (backlogAtBob == null && backlog.all { bob.has(it) }) backlogAtBob = scheduler.nowMillis
        }

        val sosTime = checkNotNull(sosAtCarol) { "the SOS never reached Carol" }
        val backlogTime = checkNotNull(backlogAtBob) { "the backlog never reached Bob" }
        assertTrue(backlogTime > 6_000, "the backlog should take several messages, took $backlogTime ms")
        // Without the shared priority queue, Carol's messages would wait behind
        // all of Bob's, and the SOS would arrive after Bob's backlog.
        assertTrue(sosTime < backlogTime, "SOS reached Carol at $sosTime ms, Bob's backlog done at $backlogTime ms")
        assertEquals(0, hub.radio.queuedCount)
    }

    @Test
    fun `closing a link throws away its queued messages and frees the radio`() {
        val scheduler = Scheduler()
        val hub = SimPhone(1, scheduler, slowRadio)
        val bob = SimPhone(2, scheduler, slowRadio)
        val carol = SimPhone(3, scheduler, slowRadio)
        val backlog = (1..100).map { hub.writePerson("Person $it") }

        val toBob = SimLink(scheduler, hub, bob, Latency.constant(10))
        toBob.start()
        scheduler.runUntil(1_000) // Bob's backlog is queued; the first message is being sent
        assertTrue(hub.radio.queuedCount >= 2, "expected a queued backlog, found ${hub.radio.queuedCount}")

        toBob.close()
        SimLink(scheduler, hub, carol, Latency.constant(10)).start()
        while (scheduler.runNext()) {
            // run to the end
        }

        assertTrue(backlog.all { carol.has(it) }, "Carol should get everything")
        assertTrue(backlog.none { bob.has(it) }, "nothing should reach Bob after the link closed")
        assertEquals(0, hub.radio.queuedCount)
    }

    @Test
    fun `over 5 hops an SOS arrives before normal records queued at the same time`() {
        val scheduler = Scheduler()
        val chain = (0..5).map { SimPhone(it, scheduler, Bandwidth.bytesPerSecond(20_000)) }
        // Phone 0 writes a backlog and an SOS at the same moment, SOS last.
        val normal = (1..100).map { chain[0].writePerson("Person $it") }
        val sos = chain[0].writeRescue()

        // Neighbours resync every 200 ms once their last sync has finished, until the far end has everything.
        val links = arrayOfNulls<SimLink>(chain.size - 1)
        fun resync() {
            for (i in links.indices) {
                val link = links[i]
                if (link == null || !link.isOpen || link.isFinished) {
                    link?.close()
                    links[i] = SimLink(scheduler, chain[i], chain[i + 1], Latency.constant(10)).also { it.start() }
                }
            }
            val done = chain.last().has(sos) && normal.all { chain.last().has(it) }
            if (!done) scheduler.after(200) { resync() }
        }
        resync()

        val sosAt = LongArray(chain.size) { -1 }
        val firstNormalAt = LongArray(chain.size) { -1 }
        while (scheduler.runNext()) {
            check(scheduler.nowMillis < 300_000) { "the chain did not converge" }
            chain.forEachIndexed { k, phone ->
                if (sosAt[k] < 0 && phone.has(sos)) sosAt[k] = scheduler.nowMillis
                if (firstNormalAt[k] < 0 && normal.any { phone.has(it) }) firstNormalAt[k] = scheduler.nowMillis
            }
        }

        for (hop in 1..5) {
            assertTrue(
                sosAt[hop] in 0 until firstNormalAt[hop],
                "hop $hop: SOS at ${sosAt[hop]} ms, first normal record at ${firstNormalAt[hop]} ms",
            )
        }
    }
}
