package reliefmesh.engine.crdt

import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoNumber
import reliefmesh.engine.clock.HlcTimestamp
import reliefmesh.engine.clock.HybridLogicalClock
import reliefmesh.engine.crypto.Signature

/**
 * Observed-Remove Set (OR-set): a set that phones can add to and remove from
 * while offline, and still merge to the same result.
 *
 * How it works:
 * - Every add gives the element a unique *tag* (a fresh HLC timestamp),
 *   signed by the adding phone.
 * - A remove turns every tag of that element it has *observed* (seen) into a
 *   [Tombstone] that says who removed it and when, signed by the remover, so a
 *   merge cannot bring the element back.
 * - An element is in the set while it still has at least one live tag.
 *
 * So an add that the remover never saw survives ("add wins"), and a removed
 * element does not come back as a zombie when merging with an older copy.
 *
 * Every change leaves a timestamp (the tag, or the tombstone's removedAt), so
 * version vectors see every add and remove (ADR-006).
 *
 * Stored in canonical form: only live tags in [adds], no empty entries, all
 * sorted. Two sets that know the same adds and removes are therefore equal,
 * and iteration order is the same on every phone (design rule 7).
 *
 * Immutable. Signatures are checked by the record that owns the set, which
 * knows the record id and field (ADR-008).
 */
@Serializable(with = OrSetSerializer::class)
class OrSet<E : Comparable<E>> private constructor(
    /** element -> (live tag -> the adder's signature). Sorted. */
    private val adds: Map<E, Map<HlcTimestamp, Signature>>,
    /** Removed tags. Never deleted (ADR-004). Sorted by tag, then removedAt. */
    val tombstones: Set<Tombstone>,
) {
    /** The elements currently in the set, in sorted order. */
    val elements: Set<E> get() = adds.keys

    /** Every live add, with its tag and signature, sorted by element then tag. */
    val liveAdds: List<TaggedElement<E>>
        get() = adds.flatMap { (element, tags) -> tags.map { (tag, sig) -> TaggedElement(element, tag, sig) } }

    /** How many removed tags this set remembers. Grows forever; see ADR-004. */
    val tombstoneCount: Int get() = tombstones.size

    /** Every timestamp in this set: live tags, removed tags and remove times. */
    val timestamps: List<HlcTimestamp>
        get() = adds.values.flatMap { it.keys } + tombstones.flatMap { listOf(it.tag, it.removedAt) }

    operator fun contains(element: E): Boolean = element in adds

    /** Add [element] with a fresh tag from [clock], signed by [sign]. */
    fun add(
        element: E,
        clock: HybridLogicalClock,
        sign: (tag: HlcTimestamp) -> Signature = { Signature.NONE },
    ): OrSet<E> {
        val tag = clock.now()
        val tags = adds[element].orEmpty() + (tag to sign(tag))
        return build(adds + (element to tags), tombstones)
    }

    /**
     * Remove [element]: tombstone every tag of it that this phone has seen,
     * stamped with one remove time from [clock] and signed per tag by [sign].
     */
    fun remove(
        element: E,
        clock: HybridLogicalClock,
        sign: (tag: HlcTimestamp, removedAt: HlcTimestamp) -> Signature = { _, _ -> Signature.NONE },
    ): OrSet<E> {
        val observedTags = adds[element] ?: return this // not here: nothing to remove
        val removedAt = clock.now()
        val newTombstones = observedTags.keys.map { tag -> Tombstone(tag, removedAt, sign(tag, removedAt)) }
        return build(adds - element, tombstones + newTombstones)
    }

    /**
     * Combine with another phone's copy: union the adds, union the tombstones,
     * then drop removed tags. Plain unions, so the three CRDT laws hold.
     *
     * @throws DuplicateTagException if one tag is claimed by two different
     *   elements, or one write carries two different signatures (impossible
     *   for honest phones: a bug or a forged record).
     */
    fun merge(other: OrSet<E>): OrSet<E> {
        val allElements = adds.keys + other.adds.keys
        val allAdds = allElements.associateWith { element ->
            unionSigned(adds[element].orEmpty(), other.adds[element].orEmpty())
        }
        return build(allAdds, tombstones + other.tombstones)
    }

    override fun equals(other: Any?): Boolean =
        other is OrSet<*> && adds == other.adds && tombstones == other.tombstones

    override fun hashCode(): Int = 31 * adds.hashCode() + tombstones.hashCode()

    override fun toString(): String = "OrSet(adds=$adds, tombstones=$tombstones)"

    /** The raw parts, for the serializer only. */
    internal val addsForSerialization: Map<E, Map<HlcTimestamp, Signature>> get() = adds

    companion object {
        fun <E : Comparable<E>> empty(): OrSet<E> = OrSet(sortedMapOf(), sortedSetOf())

        /**
         * Rebuild a set from decoded parts. Goes through [build], so bytes from
         * another phone are checked and put into canonical form like any merge.
         */
        internal fun <E : Comparable<E>> fromParts(
            adds: Map<E, Map<HlcTimestamp, Signature>>,
            tombstones: Collection<Tombstone>,
        ): OrSet<E> = build(adds, tombstones)

        private fun unionSigned(
            a: Map<HlcTimestamp, Signature>,
            b: Map<HlcTimestamp, Signature>,
        ): Map<HlcTimestamp, Signature> {
            val result = a.toMutableMap()
            for ((tag, sig) in b) {
                val existing = result.put(tag, sig)
                if (existing != null && existing != sig) throw DuplicateTagException(tag, existing, sig)
            }
            return result
        }

        /** Put any adds/tombstones into canonical form, checking the invariants. */
        private fun <E : Comparable<E>> build(
            adds: Map<E, Map<HlcTimestamp, Signature>>,
            tombstones: Collection<Tombstone>,
        ): OrSet<E> {
            // One (tag, removedAt) pair is one remove: it must have one signature.
            val canonicalTombstones = sortedSetOf<Tombstone>()
            tombstones.groupBy { it.tag to it.removedAt }.values.forEach { same ->
                if (same.distinct().size > 1) throw DuplicateTagException(same[0].tag, same[0], same[1])
                canonicalTombstones += same[0]
            }
            val removedTags = canonicalTombstones.mapTo(HashSet()) { it.tag } // lookups only, never iterated

            val live = sortedMapOf<E, Map<HlcTimestamp, Signature>>()
            val ownerOfTag = HashMap<HlcTimestamp, E>() // lookups only, never iterated
            for ((element, tags) in adds.toSortedMap()) {
                for (tag in tags.keys) {
                    val previousOwner = ownerOfTag.put(tag, element)
                    if (previousOwner != null && previousOwner != element) {
                        throw DuplicateTagException(tag, previousOwner, element)
                    }
                }
                val liveTags = tags.filterKeys { it !in removedTags }.toSortedMap()
                if (liveTags.isNotEmpty()) live[element] = liveTags
            }
            return OrSet(live, canonicalTombstones)
        }
    }
}

/** One live add: [element] was added with [tag], signed by the adder. */
data class TaggedElement<E>(val element: E, val tag: HlcTimestamp, val signature: Signature)

/** Tag [tag] was removed at [removedAt] by phone `removedAt.nodeId`, who signed it. */
@Serializable
data class Tombstone(
    @ProtoNumber(1) val tag: HlcTimestamp,
    @ProtoNumber(2) val removedAt: HlcTimestamp,
    @ProtoNumber(3) val signature: Signature = Signature.NONE,
) : Comparable<Tombstone> {
    override fun compareTo(other: Tombstone): Int =
        compareValuesBy(this, other, { it.tag }, { it.removedAt })
}

/** One tag or remove is claimed twice with different contents: a bug or a forged record. */
class DuplicateTagException(
    val tag: HlcTimestamp,
    val first: Any?,
    val second: Any?,
) : IllegalStateException("Tag $tag is claimed twice with different contents: '$first' and '$second'")
