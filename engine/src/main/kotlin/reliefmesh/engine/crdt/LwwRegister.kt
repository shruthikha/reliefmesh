package reliefmesh.engine.crdt

import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoNumber
import reliefmesh.engine.clock.HlcTimestamp
import reliefmesh.engine.clock.HybridLogicalClock

/**
 * Last-Writer-Wins register: holds one value (e.g. a person's status) together
 * with the HLC timestamp of the edit that set it.
 *
 * Merging two copies keeps the one with the bigger timestamp. Because HLC
 * timestamps are totally ordered, merge() is
 * - commutative:  a.merge(b) == b.merge(a)
 * - associative:  a.merge(b).merge(c) == a.merge(b.merge(c))
 * - idempotent:   a.merge(a) == a
 * so every phone ends up with the same value whatever order edits arrive in.
 *
 * Immutable: merge() and set() return a new register and never change this one.
 *
 * Invariant: one timestamp belongs to exactly one write. An HLC never hands out
 * the same timestamp twice, and the node id makes timestamps from different
 * phones different. So two registers with equal timestamps but different
 * values can only come from a bug or a forged record, and merge() refuses them.
 */
@Serializable
data class LwwRegister<T>(
    @ProtoNumber(1) val value: T,
    @ProtoNumber(2) val timestamp: HlcTimestamp,
) {
    /** Combine with another phone's copy of the same field. The later write wins. */
    fun merge(other: LwwRegister<T>): LwwRegister<T> {
        val order = timestamp.compareTo(other.timestamp)
        return when {
            order > 0 -> this
            order < 0 -> other
            value == other.value -> this
            else -> throw ConflictingWriteException(this, other)
        }
    }

    /**
     * A local edit: the new value, stamped with a fresh timestamp from [clock].
     *
     * The clock first *receives* the current timestamp, so the new timestamp is
     * always bigger than the one it replaces. Without that, a phone whose clock
     * had not yet seen the current write would stamp an older timestamp, and
     * its edit would silently lose at the next merge.
     */
    fun set(newValue: T, clock: HybridLogicalClock): LwwRegister<T> =
        LwwRegister(newValue, clock.receive(timestamp))

    companion object {
        /** The first write of a field. */
        fun <T> create(value: T, clock: HybridLogicalClock): LwwRegister<T> =
            LwwRegister(value, clock.now())
    }
}

/** Two different values claim the same timestamp: a bug or a forged record. */
class ConflictingWriteException(
    val first: LwwRegister<*>,
    val second: LwwRegister<*>,
) : IllegalStateException(
    "Two different writes share timestamp ${first.timestamp}: " +
        "'${first.value}' vs '${second.value}'",
)
