package reliefmesh.simulator

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import reliefmesh.engine.record.Location
import reliefmesh.engine.record.RecordId
import reliefmesh.engine.record.RescueRequest
import kotlin.random.Random

class FailureTest {
    private val here = Location.ofDegrees(14.5995, 120.9842)

    private fun SimPhone.writeRescue(): RecordId {
        val record = RescueRequest.create(replica.author, here, 2, needs = listOf("water"))
        replica.writeLocal(record)
        return record.id
    }

    private fun SimPhone.ids(): Set<RecordId> = replica.records.map { it.id }.toSet()

    @Test
    fun `a link that breaks at any message loses no records`() {
        // Break the link before each message in turn, then sync cleanly. Covers every
        // point in the conversation, including the first Hello and the last Done.
        for (breakAt in 0..12) {
            val scheduler = Scheduler()
            val alice = SimPhone(1, scheduler.clock)
            val bob = SimPhone(2, scheduler.clock)
            val written = setOf(alice.writeRescue(), alice.writeRescue(), bob.writeRescue())

            var messages = 0
            SimLink(scheduler, alice, bob, Latency.constant(5), LinkFaults { messages++ == breakAt }).start()
            scheduler.runUntil(1_000)

            SimLink(scheduler, alice, bob, Latency.constant(5)).start()
            scheduler.runUntil(2_000)

            assertEquals(written, alice.ids(), "alice after a break before message $breakAt")
            assertEquals(written, bob.ids(), "bob after a break before message $breakAt")
        }
    }

    @Test
    fun `a mesh with link breaks and phone outages converges with no records lost`() {
        for (seed in 1L..3L) {
            val scheduler = Scheduler()
            val faultRandom = Random(seed * 13 + 5)
            val phones = (1..6).map { SimPhone(it, scheduler.clock) }
            val written = mutableSetOf<RecordId>()
            phones.forEach { repeat(2) { _ -> written += it.writeRescue() } }
            // Each phone writes three more records at seeded times during the run.
            val writeRandom = Random(seed * 101 + 3)
            phones.forEach { phone ->
                repeat(3) {
                    scheduler.at(writeRandom.nextLong(10_000, 200_000)) { written += phone.writeRescue() }
                }
            }

            var breaks = 0
            val faults = LinkFaults {
                (faultRandom.nextDouble() < 0.2).also { if (it) breaks++ }
            }
            val mobility = Mobility(
                scheduler, phones, Zone(300.0, 300.0), seed, 60.0, Latency.constant(20),
                minSpeedMetresPerSecond = 0.5, maxSpeedMetresPerSecond = 2.0,
                faults = faults, outageChancePerStep = 0.05, outageSteps = 1..10,
            )
            mobility.start()

            var offlineSamples = 0
            for (k in 0 until 300) {
                scheduler.at(k * 1_000L + 500) { offlineSamples += phones.count { !it.online } }
            }
            scheduler.runUntil(300_000)
            mobility.stop()
            while (scheduler.runNext()) {
                // let the links that are still open finish
            }

            assertTrue(breaks > 0, "seed $seed: no link broke, so the test proves nothing")
            assertTrue(offlineSamples > 0, "seed $seed: no phone went offline, so the test proves nothing")

            // A clean finish: every pair meets twice with no faults. ADR-007's promise
            // is that nothing is lost, so every phone must now hold every record.
            repeat(2) {
                for (i in phones.indices) for (j in i + 1 until phones.size) {
                    SimLink(scheduler, phones[i], phones[j], Latency.constant(5)).start()
                }
                while (scheduler.runNext()) {
                    // drain
                }
            }
            phones.forEach { phone ->
                assertEquals(written, phone.ids(), "seed $seed: phone ${phone.number} is missing records")
            }
        }
    }

    @Test
    fun `an offline phone has no open links and comes back into contact afterwards`() {
        val scheduler = Scheduler()
        val alice = SimPhone(1, scheduler.clock)
        val bob = SimPhone(2, scheduler.clock)
        // Zone and range are such that they are always in range.
        val mobility = Mobility(
            scheduler, listOf(alice, bob), Zone(10.0, 10.0), 5, 100.0, Latency.constant(10),
            minSpeedMetresPerSecond = 0.0, maxSpeedMetresPerSecond = 0.0,
            outageChancePerStep = 0.3, outageSteps = 1..4,
        )
        mobility.start()

        var sawOutage = false
        // Check half a second after each tick, when the tick's changes have taken effect.
        for (k in 0 until 600) {
            scheduler.at(k * 1_000L + 500) {
                val bothOnline = alice.online && bob.online
                if (!bothOnline) sawOutage = true
                assertEquals(
                    if (bothOnline) 1 else 0,
                    mobility.openLinkCount,
                    "at ${scheduler.nowMillis} ms, alice online=${alice.online}, bob online=${bob.online}",
                )
            }
        }
        scheduler.runUntil(600_000)
        assertTrue(sawOutage, "no outage happened, so the test proves nothing")
    }
}
