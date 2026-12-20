package reliefmesh.simulator

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SchedulerTest {
    @Test
    fun `events run in time order, not insertion order`() {
        val scheduler = Scheduler()
        val trace = mutableListOf<String>()
        scheduler.at(30) { trace += "c" }
        scheduler.at(10) { trace += "a" }
        scheduler.at(20) { trace += "b" }

        scheduler.runUntil(100)

        assertEquals(listOf("a", "b", "c"), trace)
    }

    @Test
    fun `events at the same time run in the order they were scheduled`() {
        val scheduler = Scheduler()
        val trace = mutableListOf<Int>()
        for (i in 0 until 50) {
            scheduler.at(5) { trace += i }
        }

        scheduler.runUntil(5)

        assertEquals((0 until 50).toList(), trace)
    }

    @Test
    fun `clock reads the time of the event being run`() {
        val scheduler = Scheduler()
        val seen = mutableListOf<Long>()
        scheduler.at(7) { seen += scheduler.clock.nowMillis() }
        scheduler.at(42) { seen += scheduler.clock.nowMillis() }

        scheduler.runUntil(100)

        assertEquals(listOf(7L, 42L), seen)
    }

    @Test
    fun `runUntil stops at the end time and leaves later events queued`() {
        val scheduler = Scheduler()
        var ran = 0
        scheduler.at(10) { ran++ }
        scheduler.at(11) { ran++ }

        val count = scheduler.runUntil(10)

        assertEquals(1, count)
        assertEquals(1, ran)
        assertEquals(10L, scheduler.nowMillis)
        assertEquals(1, scheduler.pendingCount)
    }

    @Test
    fun `events scheduled during a run are included when inside the window`() {
        val scheduler = Scheduler()
        val trace = mutableListOf<String>()
        scheduler.at(1) {
            trace += "first"
            scheduler.after(4) { trace += "follow-up" }
            scheduler.after(50) { trace += "too late" }
        }

        scheduler.runUntil(10)

        assertEquals(listOf("first", "follow-up"), trace)
        assertTrue(scheduler.pendingCount == 1)
    }

    @Test
    fun `after is relative to the current virtual time`() {
        val scheduler = Scheduler()
        var firedAt = -1L
        scheduler.at(100) {
            scheduler.after(25) { firedAt = scheduler.nowMillis }
        }

        scheduler.runUntil(200)

        assertEquals(125L, firedAt)
    }

    @Test
    fun `scheduling in the past is rejected`() {
        val scheduler = Scheduler()
        scheduler.runUntil(50)

        assertThrows(IllegalArgumentException::class.java) { scheduler.at(49) {} }
        assertThrows(IllegalArgumentException::class.java) { scheduler.after(-1) {} }
    }

    @Test
    fun `runNext returns false on an empty queue`() {
        val scheduler = Scheduler()
        assertFalse(scheduler.runNext())
    }

    @Test
    fun `same schedule always produces the same trace`() {
        fun traceOfRun(): List<String> {
            val scheduler = Scheduler()
            val trace = mutableListOf<String>()
            for (phone in 0 until 20) {
                scheduler.at((phone * 7 % 5).toLong()) { trace += "phone$phone@${scheduler.nowMillis}" }
            }
            scheduler.runUntil(10)
            return trace
        }

        assertEquals(traceOfRun(), traceOfRun())
    }
}
