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
 * phone, and every message a session sends is delivered to the other session
 * through the [Scheduler], [Latency] milliseconds later.
 *
 * Ordering: the Transport contract says messages arrive in order. Latency may
 * vary per message, so each direction remembers the arrival time of its last
 * message and never schedules an arrival earlier than that. Events at the same
 * virtual time run in scheduling order (ADR-009), so the order is kept.
 *
 * Closing: [close] drops everything still in flight, and nothing more is sent.
 * A sync cut short this way leaves the phones in the state ADR-007 describes.
 * If a session breaks the protocol, the link closes itself.
 */
class SimLink(
    private val scheduler: Scheduler,
    a: SimPhone,
    b: SimPhone,
    private val latency: Latency,
    private val faults: LinkFaults = LinkFaults.NONE,
) {
    /** One direction of the link: when its last message arrives, so later messages cannot overtake it. */
    private class Lane {
        var lastArrivalMillis: Long = 0
    }

    private val toA = Lane()
    private val toB = Lane()

    private val sessionA: SyncSession
    private val sessionB: SyncSession

    init {
        sessionA = SyncSession(a.replica) { bytes, _ -> carry(bytes, toB) { sessionB.onMessage(it) } }
        sessionB = SyncSession(b.replica) { bytes, _ -> carry(bytes, toA) { sessionA.onMessage(it) } }
    }

    var isOpen: Boolean = true
        private set

    /** Starts the sync conversation on both ends. Call once. */
    fun start() {
        sessionA.start()
        sessionB.start()
    }

    /** Drops the link. Messages still in flight are discarded when they would arrive. */
    fun close() {
        isOpen = false
    }

    private fun carry(bytes: ByteArray, lane: Lane, receive: (ByteArray) -> Unit) {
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
