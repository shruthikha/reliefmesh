package reliefmesh.simulator

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import reliefmesh.engine.record.Location
import reliefmesh.engine.record.RecordId
import reliefmesh.engine.record.RescueRequest
import kotlin.math.sqrt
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
            val phones = (1..5).map { SimPhone(it, scheduler) }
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
        val phones = (1..4).map { SimPhone(it, scheduler) }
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
        val alice = SimPhone(1, scheduler)
        val bob = SimPhone(2, scheduler)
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

    @Test
    fun `phones that stay in range pass on a record written after their first sync`() {
        val scheduler = Scheduler()
        val phones = (1..3).map { SimPhone(it, scheduler) }
        // Always in range of each other, never moving. The fallback resync is
        // far away, so only the summary check can trigger the resync.
        val mobility = Mobility(
            scheduler, phones, Zone(10.0, 10.0), 1, 100.0, Latency.constant(10),
            minSpeedMetresPerSecond = 0.0, maxSpeedMetresPerSecond = 0.0,
            resyncMillis = 1_000_000,
        )
        mobility.start()
        scheduler.runUntil(5_000) // the first syncs are long finished
        val late = phones[0].writeRescue()

        scheduler.runUntil(6_500) // the next tick sees the summaries differ
        phones.forEach { assertTrue(late in it.ids(), "phone ${it.number} never got the late record") }
    }

    @Test
    fun `a pair with nothing new does not resync`() {
        val scheduler = Scheduler()
        val alice = SimPhone(1, scheduler)
        val bob = SimPhone(2, scheduler)
        alice.writeRescue()
        bob.writeRescue()
        val mobility = Mobility(
            scheduler, listOf(alice, bob), Zone(10.0, 10.0), 1, 100.0, Latency.constant(10),
            minSpeedMetresPerSecond = 0.0, maxSpeedMetresPerSecond = 0.0,
            resyncMillis = 10_000,
        )
        mobility.start()
        scheduler.runUntil(60_000)

        // Equal summaries and nothing unpromised: the stores are the same.
        assertEquals(1, mobility.syncsStarted)
        assertEquals(alice.ids(), bob.ids())
    }

    @Test
    fun `a record from a sync that broke before Done is passed on by the fallback resync`() {
        val scheduler = Scheduler()
        val alice = SimPhone(1, scheduler)
        val bob = SimPhone(2, scheduler)
        val carol = SimPhone(3, scheduler)
        // Bob and Carol stand together and sync at once; their summaries then agree.
        val mobility = Mobility(
            scheduler, listOf(bob, carol), Zone(10.0, 10.0), 1, 100.0, Latency.constant(10),
            minSpeedMetresPerSecond = 0.0, maxSpeedMetresPerSecond = 0.0,
            resyncMillis = 10_000,
        )
        mobility.start()
        scheduler.runUntil(2_000)

        // Alice passes by. The link closes the moment her record reaches Bob, so
        // her Done (the next event) is lost: Bob holds the record unpromised.
        val record = alice.writeRescue()
        val link = SimLink(scheduler, alice, bob, Latency.constant(10))
        link.start()
        while (record !in bob.ids()) check(scheduler.runNext()) { "the record never reached Bob" }
        link.close()
        scheduler.runUntil(3_000)
        assertEquals(bob.replica.summary, carol.replica.summary, "but his summary does not promise it")

        scheduler.runUntil(9_500)
        assertFalse(record in carol.ids(), "equal summaries: no resync before the fallback")
        scheduler.runUntil(11_000) // the fallback, 10 s after Bob and Carol's last sync
        assertTrue(record in carol.ids(), "the fallback resync should pass the record on")
    }

    @Test
    fun `a waypoint walker stays in the zone, never speeds, and pauses on arrival`() {
        val zone = Zone(200.0, 100.0)
        val walker = WaypointWalker(zone, Random(5), minSpeed = 0.5, maxSpeed = 1.5, stepSeconds = 1.0)
        var position = walker.startPosition()
        var still = 0
        repeat(10_000) {
            val next = walker.next(position)
            val step = sqrt(next.distanceSquaredTo(position))
            assertTrue(step <= 1.5 + 1e-9, "a step of $step m is faster than the top speed")
            assertTrue(next.x in 0.0..200.0 && next.y in 0.0..100.0, "left the zone: $next")
            if (step == 0.0) still++
            position = next
        }
        assertTrue(still in 1 until 10_000, "expected some pauses, and mostly walking: $still still steps")
    }

    @Test
    fun `waypoint walkers travel far, where random walkers stay put`() {
        fun farthest(model: MovementModel): Double {
            val walker = model.create(Zone(1_000.0, 1_000.0), Random(8), 1.0, 1.0, 1.0)
            val start = walker.startPosition()
            var position = start
            var farthest = 0.0
            repeat(300) {
                position = walker.next(position)
                farthest = maxOf(farthest, sqrt(position.distanceSquaredTo(start)))
            }
            return farthest
        }
        // Five minutes at 1 m/s.
        assertTrue(farthest(MovementModel.RANDOM_WAYPOINT) > 150.0)
        assertTrue(farthest(MovementModel.RANDOM_WALK) < 60.0)
    }

    @Test
    fun `two phones that start far apart meet under random waypoint`() {
        val scheduler = Scheduler()
        val alice = SimPhone(1, scheduler)
        val bob = SimPhone(2, scheduler)
        val record = alice.writeRescue()
        val mobility = Mobility(
            scheduler, listOf(alice, bob), Zone(800.0, 800.0), 3, 50.0, Latency.constant(20),
            movement = MovementModel.RANDOM_WAYPOINT,
        )
        mobility.start()
        assertEquals(0, mobility.openLinkCount, "they should start out of range")
        scheduler.runUntil(3_600_000)
        assertTrue(record in bob.ids(), "they never met in an hour")
    }
}
