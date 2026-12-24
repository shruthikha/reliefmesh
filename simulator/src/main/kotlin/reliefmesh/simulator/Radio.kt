package reliefmesh.simulator

import reliefmesh.engine.sync.SendPriority
import reliefmesh.engine.sync.SendQueue

/** How fast a phone's radio puts bytes on the air. Sending a message takes size / rate. */
class Bandwidth private constructor(private val bytesPerSecond: Long?) {
    /** Virtual milliseconds the radio is busy sending [bytes], rounded up. */
    fun transmitMillis(bytes: Int): Long {
        val rate = bytesPerSecond ?: return 0
        return (bytes * 1000L + rate - 1) / rate
    }

    override fun toString(): String = bytesPerSecond?.let { "$it B/s" } ?: "unlimited"

    companion object {
        /** Sending takes no time. Messages still leave in [SendQueue] order. */
        val UNLIMITED = Bandwidth(null)

        fun bytesPerSecond(rate: Long): Bandwidth {
            require(rate > 0) { "bandwidth must be positive: $rate" }
            return Bandwidth(rate)
        }
    }
}

/** One direction of one link, as the radio sees it: where a sent message goes next. */
internal interface Outlet {
    /** False once the link is closed; the radio then skips this outlet's messages. */
    val isOpen: Boolean

    /** The radio finished sending [message], queued with [priority]; it is now on its way to the peer. */
    fun onSent(message: ByteArray, priority: SendPriority)
}

/**
 * A phone's one radio: the single consumer of the phone's shared [SendQueue]
 * (design rule 6, ADR-013).
 *
 * Every link's sync session is a producer: it hands its messages to [send]
 * and moves on. The radio sends one message at a time. When it is idle, it
 * takes the most urgent waiting message, stays busy for the message's
 * [Bandwidth.transmitMillis], hands the message to its link, and takes the next.
 *
 * Deterministic: the queue order is fixed (ADR-013), and the radio's steps are
 * scheduler events, which run in a fixed order (ADR-009).
 */
class Radio internal constructor(private val scheduler: Scheduler, private val bandwidth: Bandwidth) {
    private val queue = SendQueue<Outlet>()
    private var busy = false

    /** Messages waiting to be sent. */
    val queuedCount: Int get() = queue.size

    internal fun send(outlet: Outlet, message: ByteArray, priority: SendPriority) {
        queue.add(outlet, message, priority)
        if (!busy) sendNext()
    }

    /** Drops every message still waiting for [outlet], e.g. when its link closes. */
    internal fun forget(outlet: Outlet) {
        queue.dropLane(outlet)
    }

    private fun sendNext() {
        while (true) {
            val next = queue.poll()
            if (next == null) {
                busy = false
                return
            }
            if (!next.lane.isOpen) continue // its link closed while it waited
            busy = true
            scheduler.after(bandwidth.transmitMillis(next.message.size)) {
                next.lane.onSent(next.message, next.priority)
                sendNext()
            }
            return
        }
    }
}
