package reliefmesh.simulator

import reliefmesh.engine.clock.Clock
import java.util.PriorityQueue

/**
 * A clock that only moves when the scheduler moves it. The engine reads time
 * through [Clock], so during a simulation every phone sees this virtual time.
 */
class VirtualClock : Clock {
    private var timeMillis: Long = 0

    override fun nowMillis(): Long = timeMillis

    internal fun setTo(newTimeMillis: Long) {
        timeMillis = newTimeMillis
    }
}

/**
 * Discrete-event scheduler. Events are actions due at a virtual time. The loop
 * takes the earliest event, jumps the clock to its time, and runs it. Nothing
 * sleeps, so a simulated hour can finish in milliseconds.
 *
 * Determinism: events at the same time run in the order they were scheduled.
 * The queue is ordered by (time, sequence number), and sequence numbers are
 * unique, so there is never a tie that depends on hash order or thread timing.
 */
class Scheduler {
    private class Event(val atMillis: Long, val sequence: Long, val action: () -> Unit)

    private val virtualClock = VirtualClock()
    private val queue = PriorityQueue<Event>(
        compareBy<Event> { it.atMillis }.thenBy { it.sequence },
    )
    private var nextSequence: Long = 0

    /** The clock every simulated phone should use. */
    val clock: Clock get() = virtualClock

    /** Current virtual time in milliseconds. */
    val nowMillis: Long get() = virtualClock.nowMillis()

    /** Number of events still waiting to run. */
    val pendingCount: Int get() = queue.size

    /** Runs [action] at virtual time [atMillis]. Scheduling in the past is an error. */
    fun at(atMillis: Long, action: () -> Unit) {
        require(atMillis >= nowMillis) {
            "cannot schedule at $atMillis, which is before now ($nowMillis)"
        }
        queue.add(Event(atMillis, nextSequence++, action))
    }

    /** Runs [action] [delayMillis] after the current virtual time. */
    fun after(delayMillis: Long, action: () -> Unit) {
        require(delayMillis >= 0) { "delay must not be negative: $delayMillis" }
        at(nowMillis + delayMillis, action)
    }

    /** Runs the next event, if any. Returns false when the queue is empty. */
    fun runNext(): Boolean {
        val event = queue.poll() ?: return false
        virtualClock.setTo(event.atMillis)
        event.action()
        return true
    }

    /**
     * Runs every event due at or before [endMillis], then sets the clock to
     * [endMillis]. Events scheduled during the run are included if they fall
     * inside the window. Returns how many events ran.
     */
    fun runUntil(endMillis: Long): Int {
        require(endMillis >= nowMillis) { "end ($endMillis) is before now ($nowMillis)" }
        var ran = 0
        while (true) {
            val next = queue.peek() ?: break
            if (next.atMillis > endMillis) break
            runNext()
            ran++
        }
        virtualClock.setTo(endMillis)
        return ran
    }
}
