package reliefmesh.simulator

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The contact oracle: what the contacts allow, before any protocol (ADR-020). */
class ContactOracleTest {
    /**
     * A, B and C in a line, 40 m apart (range 50 m: A-B and B-C in range, A-C not).
     * D far away; it walks next to C at 2.5 s.
     */
    private fun line(): Pair<ContactOracle, Scheduler> {
        val scheduler = Scheduler()
        val phones = (1..4).map { SimPhone(it, scheduler) }
        phones[0].position = Position(0.0, 0.0)
        phones[1].position = Position(40.0, 0.0)
        phones[2].position = Position(80.0, 0.0)
        phones[3].position = Position(1_000.0, 0.0)
        scheduler.at(2_500) { phones[3].position = Position(120.0, 0.0) }
        val oracle = ContactOracle(scheduler, phones, 50.0)
        oracle.start(6_000)
        scheduler.runUntil(6_000)
        return oracle to scheduler
    }

    @Test
    fun `the contact limit spreads at once along a path, and waits for a phone out of reach`() {
        val (oracle, _) = line()
        // Written on A at 0.4 s: B and C have a path at once; D only from the step after it arrives (3 s).
        assertArrayEquals(longArrayOf(400, 400, 400, 3_000), oracle.contactLimit(0, 400))
    }

    @Test
    fun `an ideal protocol pays for every hop`() {
        val (oracle, _) = line()
        assertArrayEquals(longArrayOf(400, 430, 460, 3_030), oracle.idealArrivals(0, 400, hopMillis = 30))
    }

    @Test
    fun `a tick-paced protocol moves one hop per step`() {
        val (oracle, _) = line()
        assertArrayEquals(longArrayOf(400, 1_000, 2_000, 3_000), oracle.tickPacedArrivals(0, 400))
    }

    @Test
    fun `time alone counts only steps with nobody in range`() {
        val (oracle, _) = line()
        assertEquals(3_000, oracle.aloneMillis(3, 0, 5_000), "D is alone until the 3 s step")
        assertEquals(0, oracle.aloneMillis(1, 0, 5_000), "B always has A and C")
    }

    @Test
    fun `no record in a real run arrives earlier than the contact limit`() {
        val scenario = Scenario(
            "test", phones = 40, seed = 5, records = 15, meanNeighbours = 5.0,
            editWindowMillis = 5_000, endMillis = 60_000, linkBreakRate = 0.1, outageChance = 0.01,
        )
        lateinit var oracle: ContactOracle
        val result = Bench.run(scenario) { scheduler, phones ->
            oracle = ContactOracle(scheduler, phones, scenario.radioRangeMeters).also { it.start(scenario.endMillis) }
        }
        var pairs = 0
        for (w in result.metrics.writes) {
            val limit = oracle.contactLimit(w.writer, w.atMillis)
            w.arrivals.forEachIndexed { p, at ->
                if (at >= 0) {
                    assertTrue(limit[p] in 0..at, "phone $p got ${w.id} at $at, before the limit ${limit[p]}")
                    pairs++
                }
            }
        }
        assertTrue(pairs > 100, "too few deliveries to mean anything: $pairs")
    }
}
