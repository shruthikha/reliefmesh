package reliefmesh.engine.sync

import reliefmesh.engine.record.RecordCodec
import reliefmesh.engine.version.VersionVector

/**
 * One sync conversation with one peer, as a "sans-I/O" state machine (ADR-007).
 *
 * It never waits, sleeps or starts threads. The link owner calls [start] once
 * when connected, then [onMessage] for every message that arrives; replies go
 * out through [transport]. Both phones run the same code at the same time:
 *
 *     start():        send Hello(my summary)
 *     on Hello:       send Records the peer is missing (SOS first), then Done
 *     on Records:     merge each record into the replica
 *     on Done:        all promised records arrived: adopt the peer's summary
 *
 * If the link drops before Done, the replica keeps every record it received
 * but its summary does not move, so the next sync sends the rest. Nothing is lost.
 */
class SyncSession(
    private val replica: Replica,
    private val transport: Transport,
) {
    private var started = false
    private var peerSummary: VersionVector? = null
    private var sentDone = false
    private var receivedDone = false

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
        send(SyncMessage.Hello(replica.summary))
    }

    /** @throws SyncProtocolException if the peer breaks the protocol; drop the link. */
    fun onMessage(bytes: ByteArray) {
        val message = try {
            SyncMessageCodec.decode(bytes)
        } catch (e: Exception) {
            throw SyncProtocolException("Undecodable message (${bytes.size} bytes)", e)
        }
        when (message) {
            is SyncMessage.Hello -> onHello(message.summary)
            is SyncMessage.Records -> onRecords(message)
            SyncMessage.Done -> onDone()
        }
    }

    private fun onHello(summary: VersionVector) {
        if (peerSummary != null) throw SyncProtocolException("Second Hello")
        peerSummary = summary
        sendMissingRecords(summary)
        send(SyncMessage.Done)
        sentDone = true
    }

    private fun onRecords(message: SyncMessage.Records) {
        if (peerSummary == null) throw SyncProtocolException("Records before Hello")
        for (record in message.records) {
            if (replica.receiveRemote(record.bytes)) recordsReceived++ else recordsRejected++
        }
    }

    private fun onDone() {
        val summary = peerSummary ?: throw SyncProtocolException("Done before Hello")
        if (receivedDone) throw SyncProtocolException("Second Done")
        receivedDone = true
        // Only if we really hold everything the peer's summary promises.
        if (recordsRejected == 0) replica.learnedEverythingIn(summary)
    }

    /** Pack missing records into messages of at most 32 KB each, keeping the SOS-first order. */
    private fun sendMissingRecords(peer: VersionVector) {
        val budget = SyncMessageCodec.MAX_MESSAGE_BYTES - MESSAGE_OVERHEAD_BYTES
        var batch = mutableListOf<EncodedRecord>()
        var batchBytes = 0

        for (record in replica.missingFor(peer)) {
            val bytes = RecordCodec.encode(record)
            val cost = bytes.size + PER_RECORD_OVERHEAD_BYTES
            check(cost <= budget) { "Record ${record.id} is ${bytes.size} bytes, too big for one message" }
            if (batchBytes + cost > budget) {
                send(SyncMessage.Records(batch))
                batch = mutableListOf()
                batchBytes = 0
            }
            batch += EncodedRecord(bytes)
            batchBytes += cost
            recordsSent++
        }
        if (batch.isNotEmpty()) send(SyncMessage.Records(batch))
    }

    private fun send(message: SyncMessage) = transport.send(SyncMessageCodec.encode(message))

    private companion object {
        /** Room for the message type name and framing around the record list. */
        const val MESSAGE_OVERHEAD_BYTES = 64

        /** Protobuf framing per record: field tags and length prefixes. */
        const val PER_RECORD_OVERHEAD_BYTES = 8
    }
}

/** The peer sent something that breaks the sync protocol. The link should be closed. */
class SyncProtocolException(message: String, cause: Throwable? = null) : IllegalStateException(message, cause)
