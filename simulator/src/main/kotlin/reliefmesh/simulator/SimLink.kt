package reliefmesh.simulator

import reliefmesh.engine.record.Record
import reliefmesh.engine.record.RecordCodec
import reliefmesh.engine.record.RecordId
import reliefmesh.engine.sync.Contact
import reliefmesh.engine.sync.SendPriority
import reliefmesh.engine.sync.SyncMessage
import reliefmesh.engine.sync.SyncMessageCodec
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
 *
 * Metrics: an [observer] hears about every sync started, message sent, fault
 * and Records message delivered (ADR-016). It only reads, so it does not
 * change the run.
 *
 * Sync on change (ADR-019): [onLearned] is called when a phone learned
 * something new over this link (its replica's change count moved), once its
 * side of the sync is complete, or when the link closes first. [onFinished]
 * is called once, when the sync is over. [Mobility] uses them to pass news on.
 *
 * Hello deltas (ADR-022): [contactA] and [contactB] are the two phones'
 * [Contact]s for the contact this sync belongs to, or null for full Hellos.
 */
class SimLink(
    private val scheduler: Scheduler,
    private val a: SimPhone,
    private val b: SimPhone,
    private val latency: Latency,
    private val faults: LinkFaults = LinkFaults.NONE,
    private val observer: LinkObserver = LinkObserver.NONE,
    private val onLearned: (SimPhone) -> Unit = {},
    private val onFinished: () -> Unit = {},
    private val contactA: Contact? = null,
    private val contactB: Contact? = null,
) {
    /**
     * One direction of the link. It is the radio's lane for this direction, and
     * remembers when its last message arrives, so later messages cannot overtake it.
     */
    private inner class Direction(
        val from: SimPhone,
        val to: SimPhone,
        private val receiver: () -> SyncSession,
    ) : Outlet {
        var lastArrivalMillis: Long = 0

        override val isOpen: Boolean get() = this@SimLink.isOpen

        override fun onSent(message: ByteArray, priority: SendPriority) =
            carry(message, priority, this) { receiver().onMessage(it) }
    }

    private val toA = Direction(from = b, to = a) { sessionA }
    private val toB = Direction(from = a, to = b) { sessionB }

    private val sessionA: SyncSession = SyncSession(a.replica, a.workers, contactA) { bytes, priority -> a.radio.send(toB, bytes, priority) }
    private val sessionB: SyncSession = SyncSession(b.replica, b.workers, contactB) { bytes, priority -> b.radio.send(toA, bytes, priority) }

    var isOpen: Boolean = true
        private set

    /** True once both phones have sent and received everything: the sync is over, though the link stays open. */
    val isFinished: Boolean get() = sessionA.isComplete && sessionB.isComplete

    /** Virtual time at which [start] was called. */
    var startedAtMillis: Long = -1
        private set

    private var finishReported = false

    /** Phones that learned something over this link and have not passed it on yet. */
    private var aHasNews = false
    private var bHasNews = false

    /** Starts the sync conversation on both ends. Call once. */
    fun start() {
        startedAtMillis = scheduler.nowMillis
        observer.syncStarted(a, b)
        sessionA.start()
        sessionB.start()
    }

    /** Drops the link. Queued messages are thrown away; those in flight are discarded when they would arrive. */
    fun close() {
        if (!isOpen) return
        isOpen = false
        a.radio.forget(toB)
        b.radio.forget(toA)
        // Cut short before Done: what arrived is held but unpromised. Pass it on now.
        passOnNews(a)
        passOnNews(b)
    }

    /**
     * Tells [onLearned] that [phone] has news, once. Called when the phone's
     * side of the sync is complete (it got Done and adopted the peer's summary,
     * so its next Hellos promise the news and nobody sends it back), or when
     * the link closes first.
     */
    private fun passOnNews(phone: SimPhone) {
        if (phone === a && aHasNews) {
            aHasNews = false
            onLearned(a)
        } else if (phone === b && bHasNews) {
            bHasNews = false
            onLearned(b)
        }
    }

    private fun carry(bytes: ByteArray, priority: SendPriority, lane: Direction, receive: (ByteArray) -> Unit) {
        if (!isOpen) return
        // Decoded only for an observer, and only Records messages: Hello and Done are CONTROL.
        val records = if (observer === LinkObserver.NONE || priority == SendPriority.CONTROL) null else recordsIn(bytes)
        observer.messageSent(lane.from, bytes.size, records?.size ?: 0)
        if (faults.breaksBeforeNextMessage()) {
            observer.linkBroke()
            close()
            return
        }
        val arrival = maxOf(scheduler.nowMillis + latency.nextMillis(), lane.lastArrivalMillis)
        lane.lastArrivalMillis = arrival
        scheduler.at(arrival) {
            if (!isOpen) return@at
            val changesBefore = lane.to.replica.changeCount
            try {
                if (records.isNullOrEmpty()) {
                    receive(bytes)
                } else {
                    deliverObserved(records, lane.to) { receive(bytes) }
                }
            } catch (e: SyncProtocolException) {
                close()
            }
            // Records accepted before a protocol error are kept, so they are news too.
            if (lane.to.replica.changeCount != changesBefore) {
                if (lane.to === a) aHasNews = true else bHasNews = true
            }
            val session = if (lane.to === a) sessionA else sessionB
            if (!isOpen || session.isComplete) passOnNews(lane.to)
            if (isOpen && !finishReported && isFinished) {
                finishReported = true
                onFinished()
            }
        }
    }

    /** The records a message carries, decoded; empty for Hello, Done and anything undecodable. */
    private fun recordsIn(bytes: ByteArray): List<Record> {
        val message = try {
            SyncMessageCodec.decode(bytes)
        } catch (e: Exception) {
            return emptyList()
        }
        if (message !is SyncMessage.Records) return emptyList()
        return message.records.mapNotNull {
            try {
                RecordCodec.decode(it.bytes)
            } catch (e: Exception) {
                null
            }
        }
    }

    /** Runs [receive], telling the observer which records taught [to] something and which told it nothing. */
    private fun deliverObserved(records: List<Record>, to: SimPhone, receive: () -> Unit) {
        val heldBefore = records.map { to.replica[it.id] }
        receive()
        val changed = mutableListOf<RecordId>()
        var redundant = 0
        records.forEachIndexed { i, record ->
            val before = heldBefore[i]
            val after = to.replica[record.id]
            when {
                before == null -> if (after != null) changed += record.id // new to this phone
                record.version.newerThan(before.version).isEmpty() -> redundant++ // nothing it did not have
                after != null && after.version.newerThan(before.version).isNotEmpty() -> changed += record.id // a newer edit
            }
        }
        observer.recordsDelivered(to, changed, redundant)
    }
}
