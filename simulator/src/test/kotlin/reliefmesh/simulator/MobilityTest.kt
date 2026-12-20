package reliefmesh.simulator

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import reliefmesh.engine.record.Location
import reliefmesh.engine.record.RecordId
import reliefmesh.engine.record.RescueRequest
import kotlin.random.Random

class MobilityTest {
    private val here = Location.ofDegrees(14.5995, 120.9842)

    private fun SimPhone.writeRescue(): RecordId {
        val record = RescueRequest.create(replica.author, here, 2, needs = listOf("water"))
        replica.writeLocal(record)
        return record.id
    }

    private fun SimPhone.ids(): Set<RecordId> = replica.records.map { it.id }.toSet()

    @Test
    fun `reflection folds any coordinate back into the zone`() {
        assertEquals(3.0, Zone.reflect(3.0, 10.0))
        assertEquals(3.0, Zone.reflect(-3.0, 10.0))
        assertEquals(8.0, Zone.reflect(12.0, 10.0))
        assertEquals(5.0, Zone.reflect(25.0, 10.0))
        assertEquals(0.0, Zone.reflect(0.0, 10.0))
        assertEquals(10.0, Zone.reflect(10.0, 10.0))
    }

    @Test
    fun `a walker never leaves the zone`() {
        val zone = Zone(100.0, 50.0)
        val random = Random(3)
        val walker = Walker(zone, random, minSpeed = 5.0, maxSpeed = 20.0, stepSeconds = 1.0)
        var position = zone.randomPosition(random)

        repeat(10_000) {
            position = walker.next(position)
            assertTrue(position.x in 0.0..zone.widthMeters, "x out of bounds: $position")
            assertTrue(position.y in 0.0..zone.heightMeters, "y out of bounds: $position")
        }
    }

    @Test
    fun `the same seed gives the same positions and the other seed gives others`() {
        fun positionsAfterRun(seed: Long): List<Position> {
            val scheduler = Scheduler()
            val phones = (1..5).map { SimPhone(it, scheduler.clock) }
            Mobility(scheduler, phones, Zone(500.0, 500.0), seed, 50.0, Latency.constant(10)).start()
            scheduler.runUntil(60_000)
            return phones.map { it.position }
        }

        assertEquals(positionsAfterRun(9), positionsAfterRun(9))
        assertFalse(positionsAfterRun(9) == positionsAfterRun(10))
    }

    @Test
    fun `phones that never come within range never link or exchange records`() {
        val scheduler = Scheduler()
        val phones = (1..4).map { SimPhone(it, scheduler.clock) }
        val own = phones.associateWith { it.writeRescue() }
        val mobility = Mobility(scheduler, phones, Zone(1_000.0, 1_000.0), 4, 0.0, Latency.constant(10))
        mobility.start()

        scheduler.runUntil(120_000)

        assertEquals(0, mobility.openLinkCount)
        phones.forEach { assertEquals(setOf(own.getValue(it)), it.ids()) }
    }

    @Test
    fun `a pair that meets, separates and meets again exchanges records each time`() {
        val scheduler = Scheduler()
        val alice = SimPhone(1, scheduler.clock)
        val bob = SimPhone(2, scheduler.clock)
        val aliceFirst = alice.writeRescue()
        val bobFirst = bob.writeRescue()
        // Speed 0: the phones stay where the test puts them.
        val mobility = Mobility(
            scheduler, listOf(alice, bob), Zone(1_000.0, 1_000.0), 1, 10.0, Latency.constant(10),
            minSpeedMetresPerSecond = 0.0, maxSpeedMetresPerSecond = 0.0,
        )
        mobility.start()
        alice.position = Position(100.0, 100.0)
        bob.position = Position(105.0, 100.0) // 5 m apart: in range
        // The tick of t=1000 moves them. Teleport Bob away at 5 s, back at 8 s.
        scheduler.at(5_000) { bob.position = Position(600.0, 100.0) }
        scheduler.at(8_000) { bob.position = Position(105.0, 100.0) }

        scheduler.runUntil(4_000)
        assertEquals(setOf(aliceFirst, bobFirst), alice.ids())
        assertEquals(setOf(aliceFirst, bobFirst), bob.ids())
        assertEquals(1, mobility.openLinkCount)

        scheduler.runUntil(7_000)
        assertEquals(0, mobility.openLinkCount, "the link should close once Bob is out of range")

        val bobSecond = bob.writeRescue() // written while apart
        scheduler.runUntil(12_000)
        assertEquals(1, mobility.openLinkCount)
        assertEquals(setOf(aliceFirst, bobFirst, bobSecond), alice.ids())
        assertEquals(setOf(aliceFirst, bobFirst, bobSecond), bob.ids())
    }
}
