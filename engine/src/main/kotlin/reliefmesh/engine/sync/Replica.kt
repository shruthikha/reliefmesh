package reliefmesh.engine.sync

import reliefmesh.engine.clock.ClockDriftException
import reliefmesh.engine.clock.HybridLogicalClock
import reliefmesh.engine.record.Record
import reliefmesh.engine.record.RecordCodec
import reliefmesh.engine.record.RecordId
import reliefmesh.engine.record.RecordMismatchException
import reliefmesh.engine.version.VersionVector

/**
 * One phone's copy of the shared data: its records, its clock, and its
 * summary of what it has seen.
 *
 * In-memory only; persistence and the single storage writer thread come with
 * the Android app (design rule 6). Not thread-safe.
 *
 * The [summary] promise (ADR-007): for every phone w, every edit by w up to
 * summary[w] is in this store, or was replaced by a newer edit that is. Two
 * things keep that promise true:
 * - local edits add only this phone's own entry ([writeLocal]),
 * - a peer's summary is merged in only after ALL its records arrived
 *   ([learnedEverythingIn], called on Done).
 */
class Replica(val clock: HybridLogicalClock) {
    val nodeId: String get() = clock.nodeId

    private val store = sortedMapOf<RecordId, Record>()

    var summary: VersionVector = VersionVector.EMPTY
        private set

    /** All records, sorted by id. */
    val records: Collection<Record> get() = store.values

    operator fun get(id: RecordId): Record? = store[id]

    /**
     * Save a record this phone created or edited (using [clock]).
     *
     * @throws IllegalArgumentException if the record holds no edit by this phone.
     */
    fun writeLocal(record: Record) {
        val myLatest = requireNotNull(record.version[nodeId]) {
            "writeLocal() is for edits made on this phone ($nodeId); record ${record.id} has none"
        }
        store[record.id] = store[record.id]?.mergeWith(record) ?: record
        summary = summary.withSeen(myLatest)
    }

    /**
     * Records the peer with summary [peer] is missing: every record holding an
     * edit the peer has not seen. SOS first (design rule 3), then by id, so the
     * order is the same on every run (design rule 7).
     */
    fun missingFor(peer: VersionVector): List<Record> =
        store.values
            .filter { it.version.newerThan(peer).isNotEmpty() }
            .sortedWith(compareBy<Record>({ it.priority.ordinal }, { it.id }))

    /**
     * Merge a record received from another phone.
     *
     * @return false if it was rejected: undecodable bytes, a clock too far in
     *   the future, or a conflict with the record we hold. The store is unchanged.
     */
    fun receiveRemote(bytes: ByteArray): Boolean {
        val record = try {
            RecordCodec.decode(bytes)
        } catch (e: Exception) {
            return false
        }
        val existing = store[record.id]
        val merged = try {
            existing?.mergeWith(record) ?: record
        } catch (e: RecordMismatchException) {
            return false
        } catch (e: IllegalStateException) { // e.g. ConflictingWriteException, DuplicateTagException
            return false
        }
        try {
            // Move our clock past every edit we now hold, so our next edit is newer.
            record.version.entries.maxOrNull()?.let { clock.receive(it) }
        } catch (e: ClockDriftException) {
            return false
        }
        store[record.id] = merged
        return true
    }

    /** Called when a peer finished sending everything its [peerSummary] promised. */
    fun learnedEverythingIn(peerSummary: VersionVector) {
        summary = summary.merge(peerSummary)
    }
}
