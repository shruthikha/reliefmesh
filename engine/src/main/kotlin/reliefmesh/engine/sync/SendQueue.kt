package reliefmesh.engine.sync

/**
 * How urgent an outgoing message is. The order of the entries is the send
 * order: [CONTROL] before [SOS] before [NORMAL].
 */
enum class SendPriority {
    /** Hello and Done: a few bytes each, and the peer cannot move on without them. */
    CONTROL,

    /** A Records message carrying SOS records (design rule 3). */
    SOS,

    /** Every other Records message. */
    NORMAL,
}

/**
 * The one outgoing queue a phone shares between all its links (design rule 6),
 * ADR-013.
 *
 * Producer-consumer: each link's sync session is a producer that [add]s
 * messages and moves on. The phone's radio is the single consumer that [poll]s
 * the next message whenever it finishes sending the last one.
 *
 * Order:
 * - **Within one link (lane), first in, first out, always.** The sync protocol
 *   needs it: a link's Done must not overtake the Records it vouches for (ADR-007).
 * - **Between links, the most urgent head goes first.** Only the first message
 *   of each lane competes; the lowest [SendPriority] wins, and a tie goes to
 *   the message added first. So an SOS for one peer overtakes a backlog of
 *   normal messages for another peer.
 *
 * Deterministic: lanes are kept in the order they were first used, and every
 * message gets a sequence number, so the order never depends on hashing.
 *
 * NORMAL messages wait while more urgent ones keep coming. That is intended:
 * SOS traffic is small, and it is what must get through first.
 *
 * Not thread-safe. The simulator uses it from its one event thread; the
 * Android app must guard it with a lock (link threads add, the sender polls).
 *
 * @param L identifies a lane, normally one direction of one link.
 */
class SendQueue<L : Any> {
    /** One queued message, as [poll] returns it. */
    class Outgoing<L>(val lane: L, val message: ByteArray, val priority: SendPriority, internal val sequence: Long)

    private val lanes = LinkedHashMap<L, ArrayDeque<Outgoing<L>>>()
    private var nextSequence = 0L

    /** Number of messages waiting, over all lanes. */
    var size: Int = 0
        private set

    fun isEmpty(): Boolean = size == 0

    fun add(lane: L, message: ByteArray, priority: SendPriority) {
        lanes.getOrPut(lane) { ArrayDeque() }.addLast(Outgoing(lane, message, priority, nextSequence++))
        size++
    }

    /** Removes and returns the most urgent lane head, or null if nothing is waiting. */
    fun poll(): Outgoing<L>? {
        var best: ArrayDeque<Outgoing<L>>? = null
        for (queue in lanes.values) {
            val head = queue.first()
            val current = best?.first()
            if (current == null || head.isMoreUrgentThan(current)) best = queue
        }
        val queue = best ?: return null
        val next = queue.removeFirst()
        if (queue.isEmpty()) lanes.remove(next.lane)
        size--
        return next
    }

    /** Throws away everything waiting in [lane], e.g. when its link closes. Returns how many were dropped. */
    fun dropLane(lane: L): Int {
        val dropped = lanes.remove(lane)?.size ?: 0
        size -= dropped
        return dropped
    }

    private fun Outgoing<L>.isMoreUrgentThan(other: Outgoing<L>): Boolean =
        priority < other.priority || (priority == other.priority && sequence < other.sequence)
}
