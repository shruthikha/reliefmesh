package reliefmesh.engine.sync

import reliefmesh.engine.clock.HlcTimestamp
import reliefmesh.engine.version.VersionVector

/**
 * A Hello in full: its number in the contact, the summary, and the dots.
 * For a Hello this phone sent, the dots are the ones the peer was told; for
 * one it received, the ones it rebuilt.
 */
data class HelloState(val seq: Int, val summary: VersionVector, val dots: List<HlcTimestamp>)

/** A Hello to send, and what it tells the peer in full. */
class OutgoingHello(val message: SyncMessage.Hello, val told: HelloState)

/**
 * What one phone and one peer told each other in Hellos during one contact
 * (ADR-022): one stretch of time connected, possibly many syncs. The link
 * owner makes a new one for every contact, gives it to each [SyncSession] on
 * that contact in turn, and drops it when the contact ends. It is never kept
 * across contacts or looked up by peer id: a delta applied to another
 * contact's Hello could claim edits the sender never had.
 *
 * Not thread-safe: the sessions of one contact run one after another, on one thread.
 */
class Contact {
    private var nextSeq = 1

    /** True once the peer sent a Hello with a sequence number: it understands deltas. */
    private var peerTakesDeltas = false

    /** This phone's latest Hello the peer is known to have applied (it sent Done after it). */
    private var appliedByPeer: HelloState? = null

    /** The peer's latest Hello this phone applied, rebuilt in full. */
    private var fromPeer: HelloState? = null

    /**
     * The next Hello for [summary] and [dots]: a delta against [appliedByPeer]
     * when the peer takes deltas and the delta is smaller and fits, else full.
     */
    fun hello(summary: VersionVector, dots: List<HlcTimestamp>, maxBytes: Int = SyncMessageCodec.MAX_MESSAGE_BYTES): OutgoingHello {
        val seq = nextSeq++
        val full = SyncMessage.Hello.fitting(summary, dots, maxBytes, seq)
        val base = appliedByPeer
        if (peerTakesDeltas && base != null) {
            val delta = delta(seq, base, summary, dots)
            val size = SyncMessageCodec.encode(delta).size
            if (size <= maxBytes && size < SyncMessageCodec.encode(full).size) {
                return OutgoingHello(delta, HelloState(seq, summary, dots))
            }
        }
        return OutgoingHello(full, HelloState(seq, summary, full.dots))
    }

    /**
     * [told] again as a full Hello, with the same seq, summary and dots: the
     * answer to [SyncMessage.NeedFullHello]. Never a newer state: the peer has
     * already answered the original and will adopt this summary at Done.
     */
    fun fullHello(told: HelloState, maxBytes: Int = SyncMessageCodec.MAX_MESSAGE_BYTES): OutgoingHello {
        val full = SyncMessage.Hello.fitting(told.summary, told.dots, maxBytes, told.seq)
        return OutgoingHello(full, told.copy(dots = full.dots))
    }

    /** The peer applied [told] (its Done arrived after it): later Hellos may build on it. */
    fun applied(told: HelloState) {
        if (told.seq > (appliedByPeer?.seq ?: 0)) appliedByPeer = told
    }

    /**
     * The peer's Hello in full, or null if it is a delta this phone cannot
     * rebuild: its base is not the peer's latest Hello applied here. Then ask
     * for a full Hello; never guess.
     */
    fun receive(hello: SyncMessage.Hello): HelloState? {
        if (hello.seq > 0) peerTakesDeltas = true
        val state = if (hello.base == 0) {
            HelloState(hello.seq, hello.summary, hello.dots)
        } else {
            val base = fromPeer?.takeIf { it.seq == hello.base } ?: return null
            val summary = base.summary.merge(hello.summary)
            val gone = hello.gone.toSet()
            val dots = (base.dots + hello.dots).filter { it !in gone && !summary.covers(it) }.distinct().sortedDescending()
            HelloState(hello.seq, summary, dots)
        }
        if (hello.seq > (fromPeer?.seq ?: 0)) fromPeer = state
        return state
    }

    private fun delta(seq: Int, base: HelloState, summary: VersionVector, dots: List<HlcTimestamp>): SyncMessage.Hello {
        val changed = summary.entries.filter { base.summary[it.nodeId] != it }
        val baseDots = base.dots.toSet()
        val now = dots.toSet()
        return SyncMessage.Hello(
            summary = VersionVector.of(changed),
            dots = dots.filter { it !in baseDots },
            seq = seq,
            base = base.seq,
            // Dots now covered by the summary need no listing: both sides drop those.
            gone = base.dots.filter { it !in now && !summary.covers(it) },
        )
    }

    companion object {
        /** For a [SyncSession] without a contact: full Hellos with no sequence number, as before ADR-022. */
        internal fun receiveWithout(hello: SyncMessage.Hello): HelloState? =
            if (hello.base == 0) HelloState(hello.seq, hello.summary, hello.dots) else null
    }
}
