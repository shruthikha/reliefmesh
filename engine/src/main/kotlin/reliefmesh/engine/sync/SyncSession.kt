package reliefmesh.engine.sync

import reliefmesh.engine.clock.HlcTimestamp
import reliefmesh.engine.crypto.PhoneKey
import reliefmesh.engine.record.Priority
import reliefmesh.engine.record.RecordCodec
import reliefmesh.engine.version.VersionVector

/**
 * One sync conversation with one peer, as a "sans-I/O" state machine (ADR-007).
 *
 * It never waits, sleeps or starts threads. The link owner calls [start] once
 * when connected, then [onMessage] for every message that arrives; replies go
 * out through [transport]. Both phones run the same code at the same time:
 *
 *     start():        send Hello(my summary, my dots)
 *     on Hello:       send Records the peer is missing (SOS first, in their
 *                     own messages), then Done. A record made only of edits
 *                     the peer promised or listed in its dots is skipped (ADR-021).
 *     on Records:     merge each record into the replica
 *     on Done:        all promised records arrived: adopt the peer's summary
 *
 * If the link drops before Done, the replica keeps every record it received
 * but its summary does not move, so the next sync sends the rest. Nothing is lost.
 *
 * With a [contact] (ADR-022), later Hellos of the same contact may be deltas.
 * A delta this phone cannot rebuild is answered with NeedFullHello, and the
 * peer resends the same Hello in full. Meanwhile the peer's records are
 * accepted; its summary is adopted only once the full Hello is here.
 */
class SyncSession(
    private val replica: Replica,
    /** Where incoming records are checked; see [Workers]. */
    private val workers: Workers = Workers.SEQUENTIAL,
    /** The contact this sync belongs to, for Hello deltas; null: full Hellos only, as before ADR-022. */
    private val contact: Contact? = null,
    private val transport: Transport,
) {
    private var started = false
    private var sentDone = false
    private var receivedDone = false

    /** This sync's Hello in full, as the peer was told it. */
    private var myHello: HelloState? = null
    private var resentInFull = false

    /** The peer's Hello in full, once applied. Its summary is adopted at Done. */
    internal var peerHello: HelloState? = null
        private set

    /** A delta Hello could not be rebuilt; the full one was asked for. */
    private var waitingForFullHello = false

    var recordsSent = 0
        private set
    var recordsReceived = 0
        private set
    var recordsRejected = 0
        private set

    /** True once both sides have sent everything. */
    val isComplete: Boolean get() = sentDone && receivedDone

    fun start() {
        check(!started) { "start() called twice" }
        started = true
        val summary = replica.summary
        val dots = replica.dots()
        if (contact == null) {
            val hello = SyncMessage.Hello.fitting(summary, dots)
            myHello = HelloState(0, summary, hello.dots)
            send(hello)
        } else {
            val out = contact.hello(summary, dots)
            myHello = out.told
            send(out.message)
        }
    }

    /** @throws SyncProtocolException if the peer breaks the protocol; drop the link. */
    fun onMessage(bytes: ByteArray) {
        val message = try {
            SyncMessageCodec.decode(bytes)
        } catch (e: Exception) {
            throw SyncProtocolException("Undecodable message (${bytes.size} bytes)", e)
        }
        when (message) {
            is SyncMessage.Hello -> onHello(message)
            is SyncMessage.Records -> onRecords(message)
            SyncMessage.Done -> onDone()
            SyncMessage.NeedFullHello -> onNeedFullHello()
        }
    }

    private fun onHello(message: SyncMessage.Hello) {
        if (peerHello != null) throw SyncProtocolException("Second Hello")
        if (waitingForFullHello && message.base != 0) throw SyncProtocolException("Asked for a full Hello, got a delta")
        val hello = (if (contact != null) contact.receive(message) else Contact.receiveWithout(message))
        if (hello == null) {
            // A delta on a base this phone does not hold: never guess, ask for it in full.
            waitingForFullHello = true
            send(SyncMessage.NeedFullHello)
            return
        }
        waitingForFullHello = false
        peerHello = hello
        sendMissingRecords(hello.summary, hello.dots.toSet())
        send(SyncMessage.Done)
        sentDone = true
        if (receivedDone) adoptPeerSummary() // the peer's Done came before its full Hello
    }

    private fun onNeedFullHello() {
        val mine = myHello ?: throw SyncProtocolException("NeedFullHello before start")
        if (contact == null || resentInFull) throw SyncProtocolException("NeedFullHello, but no delta was sent")
        resentInFull = true
        // The same seq, summary and dots as the delta: the peer has already answered that state.
        val out = contact.fullHello(mine)
        myHello = out.told
        send(out.message)
    }

    private fun onRecords(message: SyncMessage.Records) {
        if (peerHello == null && !waitingForFullHello) throw SyncProtocolException("Records before Hello")
        // Keys first, so the records' signatures can be checked. A key is filed
        // under the id derived from it, so it cannot impersonate another phone.
        replica.learnKeys(message.keys)
        // Fork-join (ADR-014): the expensive, pure checks may run in parallel;
        // the store is then written on this thread, in message order, so the
        // result is the same however the workers interleave.
        val checked = workers.map(message.records) { replica.check(it.bytes) }
        for (record in checked) {
            if (record != null && replica.accept(record)) recordsReceived++ else recordsRejected++
        }
    }

    private fun onDone() {
        if (peerHello == null && !waitingForFullHello) throw SyncProtocolException("Done before Hello")
        if (receivedDone) throw SyncProtocolException("Second Done")
        receivedDone = true
        // The peer sends Done only after applying this sync's Hello: later Hellos may build on it.
        myHello?.let { contact?.applied(it) }
        if (peerHello != null) adoptPeerSummary()
    }

    private fun adoptPeerSummary() {
        // Only if we really hold everything the peer's summary promises.
        if (recordsRejected == 0) replica.learnedEverythingIn(checkNotNull(peerHello).summary)
    }

    /**
     * Pack missing records into messages of at most 32 KB each, keeping the
     * SOS-first order. Each message also carries the public key of every phone
     * that wrote in its records, so the receiver can check them.
     *
     * SOS and normal records never share a message (ADR-013). The SOS message
     * is then small, gets [SendPriority.SOS] in the phone's send queue, and
     * does not wait for normal records to be transmitted with it.
     */
    private fun sendMissingRecords(peer: VersionVector, peerDots: Set<HlcTimestamp>) {
        val budget = SyncMessageCodec.MAX_MESSAGE_BYTES - MESSAGE_OVERHEAD_BYTES
        var batch = mutableListOf<EncodedRecord>()
        var batchKeys = sortedMapOf<String, PhoneKey>()
        var batchBytes = 0
        var batchPriority = Priority.SOS

        fun flush() {
            if (batch.isEmpty()) return
            send(SyncMessage.Records(batch, batchKeys.values.toList()), batchPriority.toSendPriority())
            batch = mutableListOf()
            batchKeys = sortedMapOf()
            batchBytes = 0
        }

        for (record in replica.missingFor(peer, peerDots)) {
            val bytes = RecordCodec.encode(record)
            val keys = replica.keysFor(record)
            // Size of adding this record to the current batch: keys already in it are free.
            fun cost() = bytes.size + PER_RECORD_OVERHEAD_BYTES + keys.count { it.nodeId !in batchKeys } * PER_KEY_BYTES

            if (record.priority != batchPriority || batchBytes + cost() > budget) flush()
            batchPriority = record.priority
            val cost = cost()
            check(cost <= budget) { "Record ${record.id} is ${bytes.size} bytes, too big for one message" }
            batch += EncodedRecord(bytes)
            keys.forEach { batchKeys[it.nodeId] = it }
            batchBytes += cost
            recordsSent++
        }
        flush()
    }

    private fun send(message: SyncMessage, priority: SendPriority = SendPriority.CONTROL) =
        transport.send(SyncMessageCodec.encode(message), priority)

    private fun Priority.toSendPriority(): SendPriority = when (this) {
        Priority.SOS -> SendPriority.SOS
        Priority.NORMAL -> SendPriority.NORMAL
    }

    private companion object {
        /** Room for the message type name and framing around the record list. */
        const val MESSAGE_OVERHEAD_BYTES = 64

        /** Protobuf framing per record: field tags and length prefixes. */
        const val PER_RECORD_OVERHEAD_BYTES = 8

        /** One encoded Ed25519 public key (44 bytes) plus Protobuf framing. */
        const val PER_KEY_BYTES = 50
    }
}

/** The peer sent something that breaks the sync protocol. The link should be closed. */
class SyncProtocolException(message: String, cause: Throwable? = null) : IllegalStateException(message, cause)
