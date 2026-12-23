package reliefmesh.simulator

import reliefmesh.engine.sync.SyncProtocolException
import reliefmesh.engine.sync.SyncSession

/** How long one message takes to cross a link, in virtual milliseconds. Callers supply the randomness, so it stays seeded. */
fun interface Latency {
    fun nextMillis(): Long

    companion object {
        fun constant(millis: Long): Latency {
            require(millis >= 0) { "latency must not be negative: $millis" }
            return Latency { millis }
        }
    }
}

/**
 * A simulated connection between two phones. It runs one [SyncSession] for each
 * phone. A message a session sends first waits in its phone's [Radio] queue,
 * which decides when it leaves (SOS first, ADR-013). Once sent, it reaches the
 * other session through the [Scheduler], [Latency] milliseconds later.
 *
 * Ordering: the Transport contract says messages arrive in order. The radio
 * keeps each direction first in, first out. Latency may vary per message, so
 * each direction also remembers the arrival time of its last message and never
 * schedules an arrival earlier than that. Events at the same virtual time run
 * in scheduling order (ADR-009), so the order is kept.
 *
 * Closing: [close] drops everything still queued or in flight, and nothing more
 * is sent. A sync cut short this way leaves the phones in the state ADR-007
 * describes. If a session breaks the protocol, the link closes itself.
 */
class SimLink(
    private val scheduler: Scheduler,
    private val a: SimPhone,
    private val b: SimPhone,
    private val latency: Latency,
    private val faults: LinkFaults = LinkFaults.NONE,
) {
    /**
     * One direction of the link. It is the radio's lane for this direction, and
     * remembers when its last message arrives, so later messages cannot overtake it.
     */
    private inner class Direction(private val receiver: () -> SyncSession) : Outlet {
        var lastArrivalMillis: Long = 0

        override val isOpen: Boolean get() = this@SimLink.isOpen

        override fun onSent(message: ByteArray) = carry(message, this) { receiver().onMessage(it) }
    }

    private val toA = Direction { sessionA }
    private val toB = Direction { sessionB }

    private val sessionA: SyncSession = SyncSession(a.replica, a.workers) { bytes, priority -> a.radio.send(toB, bytes, priority) }
    private val sessionB: SyncSession = SyncSession(b.replica, b.workers) { bytes, priority -> b.radio.send(toA, bytes, priority) }

    var isOpen: Boolean = true
        private set

    /** True once both phones have sent and received everything: the sync is over, though the link stays open. */
    val isFinished: Boolean get() = sessionA.isComplete && sessionB.isComplete

    /** Virtual time at which [start] was called. */
    var startedAtMillis: Long = -1
        private set

    /** Starts the sync conversation on both ends. Call once. */
    fun start() {
        startedAtMillis = scheduler.nowMillis
        sessionA.start()
        sessionB.start()
    }

    /** Drops the link. Queued messages are thrown away; those in flight are discarded when they would arrive. */
    fun close() {
        if (!isOpen) return
        isOpen = false
        a.radio.forget(toB)
        b.radio.forget(toA)
    }

    private fun carry(bytes: ByteArray, lane: Direction, receive: (ByteArray) -> Unit) {
        if (!isOpen) return
        if (faults.breaksBeforeNextMessage()) {
            close()
            return
        }
        val arrival = maxOf(scheduler.nowMillis + latency.nextMillis(), lane.lastArrivalMillis)
        lane.lastArrivalMillis = arrival
        scheduler.at(arrival) {
            if (!isOpen) return@at
            try {
                receive(bytes)
            } catch (e: SyncProtocolException) {
                close()
            }
        }
    }
}
