package reliefmesh.engine.sync

/**
 * A fake connection between two phones, made of two queues in memory.
 *
 * Messages are delivered one at a time in a fixed order, so every run is the
 * same (design rule 7). [run] can stop after any number of deliveries to fake
 * a connection that drops halfway: undelivered messages are simply lost.
 */
class InMemoryLink(a: Replica, b: Replica) {
    private val toA = ArrayDeque<ByteArray>()
    private val toB = ArrayDeque<ByteArray>()

    /** Every message sent in either direction, for size and order checks. */
    val sent = mutableListOf<SyncMessage>()

    /** The priority each message in [sent] was given, in the same order. */
    val sentPriorities = mutableListOf<SendPriority>()

    val sessionA = SyncSession(a) { bytes, priority -> toB.addLast(bytes); record(bytes, priority) }
    val sessionB = SyncSession(b) { bytes, priority -> toA.addLast(bytes); record(bytes, priority) }

    private fun record(bytes: ByteArray, priority: SendPriority) {
        sent += SyncMessageCodec.decode(bytes)
        sentPriorities += priority
    }

    /** Raw sizes of every message sent. */
    val sentSizes = mutableListOf<Int>()

    /**
     * Start both sessions and deliver messages, alternating directions, until
     * none are left or [maxDeliveries] have been delivered (the link "drops").
     * Returns the number delivered.
     */
    fun run(maxDeliveries: Int = Int.MAX_VALUE): Int {
        sessionA.start()
        sessionB.start()
        var delivered = 0
        while (delivered < maxDeliveries && (toA.isNotEmpty() || toB.isNotEmpty())) {
            if (toB.isNotEmpty()) {
                deliver(toB.removeFirst(), sessionB)
                delivered++
            }
            if (delivered < maxDeliveries && toA.isNotEmpty()) {
                deliver(toA.removeFirst(), sessionA)
                delivered++
            }
        }
        return delivered
    }

    private fun deliver(bytes: ByteArray, to: SyncSession) {
        sentSizes += bytes.size
        to.onMessage(bytes)
    }

    companion object {
        /** Connect two phones and sync to the end. */
        fun sync(a: Replica, b: Replica): InMemoryLink = InMemoryLink(a, b).also { it.run() }
    }
}
