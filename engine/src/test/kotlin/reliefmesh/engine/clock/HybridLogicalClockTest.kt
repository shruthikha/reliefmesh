package reliefmesh.engine.clock

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import kotlin.random.Random

class HybridLogicalClockTest {

    // ---- local events ------------------------------------------------------

    @Test
    fun `follows physical time when it moves forward`() {
        val physical = FakeClock(1_000)
        val hlc = HybridLogicalClock(physical, "A")

        assertEquals(HlcTimestamp(1_000, 0, "A"), hlc.now())
        physical.advance(5)
        assertEquals(HlcTimestamp(1_005, 0, "A"), hlc.now())
    }

    @Test
    fun `counter increases while physical time stands still`() {
        val hlc = HybridLogicalClock(FakeClock(1_000), "A")

        val t1 = hlc.now()
        val t2 = hlc.now()
        val t3 = hlc.now()

        assertEquals(listOf(0, 1, 2), listOf(t1.counter, t2.counter, t3.counter))
        assertTrue(t1 < t2 && t2 < t3)
    }

    @Test
    fun `never goes backwards when the physical clock does`() {
        val physical = FakeClock(10_000)
        val hlc = HybridLogicalClock(physical, "A")

        val before = hlc.now()
        physical.timeMillis = 3_000 // user set the phone's clock back
        val after = hlc.now()

        assertTrue(after > before)
        assertEquals(10_000, after.wallMillis)
    }

    // ---- receiving from other phones ---------------------------------------

    @Test
    fun `the Maria story - an edit made after seeing a fast clock still wins`() {
        // Real time is 10:00:00. Phone A's clock is 5 s fast, B's is correct.
        val clockA = FakeClock(36_005_000) // shows 10:00:05
        val clockB = FakeClock(36_000_000) // shows 10:00:00
        val phoneA = HybridLogicalClock(clockA, "A")
        val phoneB = HybridLogicalClock(clockB, "B")

        val missing = phoneA.now() // A writes "Maria: missing"

        clockB.advance(1_000) // one real second later...
        phoneB.receive(missing) // ...B receives A's record
        val found = phoneB.now() // ...and writes "Maria: found"

        assertTrue(found > missing, "B's later edit must win, got $found vs $missing")
    }

    @Test
    fun `receiving an older timestamp keeps our own time`() {
        val hlc = HybridLogicalClock(FakeClock(5_000), "B")

        val t = hlc.receive(HlcTimestamp(1_000, 7, "A"))

        assertEquals(HlcTimestamp(5_000, 0, "B"), t)
    }

    @Test
    fun `same wall time on both sides takes the bigger counter plus one`() {
        val hlc = HybridLogicalClock(FakeClock(5_000), "B")
        hlc.now()
        hlc.now() // B is at (5000, 1)

        val t = hlc.receive(HlcTimestamp(5_000, 4, "A"))

        assertEquals(HlcTimestamp(5_000, 5, "B"), t)
    }

    // ---- drift guard -------------------------------------------------------

    @Test
    fun `rejects a timestamp too far in the future and stays unchanged`() {
        val hlc = HybridLogicalClock(FakeClock(1_000), "B", maxDriftMillis = 60_000)
        val before = hlc.now()

        assertThrows<ClockDriftException> {
            hlc.receive(HlcTimestamp(1_000 + 60_001, 0, "A"))
        }
        assertEquals(before, hlc.last)
    }

    @Test
    fun `accepts a timestamp exactly at the drift limit`() {
        val hlc = HybridLogicalClock(FakeClock(1_000), "B", maxDriftMillis = 60_000)

        val t = hlc.receive(HlcTimestamp(61_000, 0, "A"))

        assertEquals(HlcTimestamp(61_000, 1, "B"), t)
    }

    // ---- randomized check --------------------------------------------------

    /**
     * Three phones with skewed clocks send messages to each other at random.
     * With a fixed seed the run is the same every time (design rule 7).
     * Checks the two HLC guarantees after every single step.
     */
    @Test
    fun `random message exchanges keep timestamps monotonic and causal`() {
        val random = Random(seed = 42)
        val skews = listOf(0L, 4_000L, -7_000L) // phone clocks disagree by seconds
        val clocks = skews.map { FakeClock(1_000_000 + it) }
        val phones = clocks.mapIndexed { i, c -> HybridLogicalClock(c, "P$i") }
        val lastSeen = phones.map { it.last }.toMutableList()

        repeat(10_000) {
            // Real time moves forward by 0-20 ms for everyone (sometimes not at all).
            val step = random.nextLong(0, 21)
            clocks.forEach { it.advance(step) }

            val sender = random.nextInt(phones.size)
            val sent = phones[sender].now()
            assertTrue(sent > lastSeen[sender], "local time went backwards on P$sender")
            lastSeen[sender] = sent

            if (random.nextBoolean()) {
                val receiver = (sender + 1 + random.nextInt(phones.size - 1)) % phones.size
                val received = phones[receiver].receive(sent)
                assertTrue(received > sent, "receive must be after send: $received vs $sent")
                assertTrue(received > lastSeen[receiver], "time went backwards on P$receiver")
                lastSeen[receiver] = received
            }
        }
    }
}
