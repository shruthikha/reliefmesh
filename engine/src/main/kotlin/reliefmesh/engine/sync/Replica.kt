package reliefmesh.engine.sync

import reliefmesh.engine.clock.ClockDriftException
import reliefmesh.engine.clock.HlcTimestamp
import reliefmesh.engine.clock.HybridLogicalClock
import reliefmesh.engine.crypto.KeyRing
import reliefmesh.engine.crypto.PhoneKey
import reliefmesh.engine.record.Author
import reliefmesh.engine.record.Record
import reliefmesh.engine.record.RecordCodec
import reliefmesh.engine.record.RecordId
import reliefmesh.engine.record.RecordMismatchException
import reliefmesh.engine.version.VersionVector

/**
 * One phone's copy of the shared data: its records, its identity and clock,
 * the public keys it knows, and its summary of what it has seen.
 *
 * In-memory only; persistence and the single storage writer thread come with
 * the Android app (design rule 6). Not thread-safe.
 *
 * Only records whose every signature checks out are ever stored (design rule
 * 4, ADR-008), so this phone can pass on everything it holds, together with
 * the keys needed to check it.
 *
 * The [summary] promise (ADR-007): for every phone w, every edit by w up to
 * summary[w] is in this store, or was replaced by a newer edit that is. Two
 * things keep that promise true:
 * - local edits add only this phone's own entry ([writeLocal]),
 * - a peer's summary is merged in only after ALL its records arrived
 *   ([learnedEverythingIn], called on Done).
 */
class Replica(
    val author: Author,
    /** How received records are checked; [RecordVerifier.DIRECT] unless the simulator says otherwise (ADR-018). */
    private val verifier: RecordVerifier = RecordVerifier.DIRECT,
) {
    val nodeId: String get() = author.nodeId
    val clock: HybridLogicalClock get() = author.clock

    /** Public keys of every phone whose writes this phone holds, including its own. */
    val keys = KeyRing.of(author.identity.publicKey)

    private val store = sortedMapOf<RecordId, Record>()

    var summary: VersionVector = VersionVector.EMPTY
        private set

    /**
     * How many times the store gained something new: a record it did not hold,
     * or an edit newer than its copy. A redundant copy does not count. The link
     * owner compares it before and after a message to see if this phone learned
     * something worth passing on at once (ADR-019).
     */
    var changeCount: Long = 0
        private set

    /** All records, sorted by id. */
    val records: Collection<Record> get() = store.values

    operator fun get(id: RecordId): Record? = store[id]

    /**
     * Save a record this phone created or edited (through its signed `with...`
     * methods, using [author]).
     *
     * @throws IllegalArgumentException if the record holds no edit by this
     *   phone, or any signature in it does not check out.
     */
    fun writeLocal(record: Record) {
        val myLatest = requireNotNull(record.version[nodeId]) {
            "writeLocal() is for edits made on this phone ($nodeId); record ${record.id} has none"
        }
        require(record.verify(keys)) { "Record ${record.id} has a missing or invalid signature" }
        store[record.id] = store[record.id]?.mergeWith(record) ?: record
        summary = summary.withSeen(myLatest)
        changeCount++
    }

    /**
     * Records the peer with summary [peer] and dots [peerDots] is missing: every
     * record holding an edit the peer has neither promised nor listed. SOS first
     * (design rule 3), then by id, so the order is the same on every run (design rule 7).
     *
     * Why a record made only of promised or listed edits can be skipped
     * (ADR-021): records travel and merge as whole states, so a copy that holds
     * writer w's edit at t holds everything w's own copy held at t. If the peer
     * holds each writer's latest edit in our copy, its copy already includes ours.
     */
    fun missingFor(peer: VersionVector, peerDots: Set<HlcTimestamp> = emptySet()): List<Record> =
        store.values
            .filter { record -> record.version.entries.any { !peer.covers(it) && it !in peerDots } }
            .sortedWith(compareBy<Record>({ it.priority.ordinal }, { it.id }))

    private var dotsCache: List<HlcTimestamp> = emptyList()
    private var dotsCacheKey: Pair<Long, VersionVector>? = null

    /**
     * The dots (ADR-021): edits this phone holds that its [summary] does not
     * promise, such as records from a sync that broke before Done, or still in
     * progress. Each is the latest edit of one writer in one held record. Newest
     * first, so that if not all fit in a Hello, the ones a peer is most likely
     * to be sending right now go first.
     */
    fun dots(): List<HlcTimestamp> {
        val key = changeCount to summary
        if (key != dotsCacheKey) {
            dotsCache = store.values
                .flatMap { record -> record.version.entries.filter { !summary.covers(it) } }
                .distinct()
                .sortedDescending()
            dotsCacheKey = key
        }
        return dotsCache
    }

    /** The public keys needed to check [record]: one per phone that wrote in it. */
    fun keysFor(record: Record): List<PhoneKey> = record.version.writers.map { checkNotNull(keys[it]) }

    /** Remember keys that arrived from a peer. Invalid key bytes are ignored. */
    fun learnKeys(newKeys: List<PhoneKey>) {
        newKeys.forEach { keys.add(it) }
    }

    /**
     * Merge a record received from another phone: [check] it, then [accept] it.
     *
     * @return false if it was rejected: undecodable bytes, a missing or invalid
     *   signature, a clock too far in the future, or a conflict with the record
     *   we hold. The store is unchanged.
     */
    fun receiveRemote(bytes: ByteArray): Boolean {
        val record = check(bytes) ?: return false
        return accept(record)
    }

    /**
     * The expensive, pure half of receiving: decode [bytes] and check every
     * signature against the keys this phone knows. Writes nothing.
     *
     * Safe to call from several threads at once, as long as nothing changes
     * this replica meanwhile (ADR-014): it only reads [keys].
     *
     * @return the checked record, or null if the bytes do not decode or any signature fails.
     */
    fun check(bytes: ByteArray): CheckedRecord? {
        val record = try {
            RecordCodec.decode(bytes)
        } catch (e: Exception) {
            return null
        }
        return if (verifier.verify(record, bytes, keys)) CheckedRecord(record) else null
    }

    /**
     * The cheap half of receiving, which writes: merge a record that passed
     * [check] into the store and move the clock past it. Only the store's one
     * writer may call this (design rule 6).
     *
     * @return false if the record was rejected: a clock too far in the future,
     *   or a conflict with the record we hold. The store is unchanged.
     */
    fun accept(checked: CheckedRecord): Boolean {
        val record = checked.record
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
        if (existing == null || record.version.newerThan(existing.version).isNotEmpty()) changeCount++
        return true
    }

    /** Called when a peer finished sending everything its [peerSummary] promised. */
    fun learnedEverythingIn(peerSummary: VersionVector) {
        summary = summary.merge(peerSummary)
    }
}

/**
 * A received record whose signatures all checked out ([Replica.check]). Only
 * the engine can make one, so [Replica.accept] can never be handed a record
 * that skipped the check (design rule 4).
 */
class CheckedRecord internal constructor(val record: Record)
