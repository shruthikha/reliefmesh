package reliefmesh.engine.crdt

import kotlinx.serialization.Serializable
import reliefmesh.engine.clock.HlcTimestamp
import reliefmesh.engine.clock.HybridLogicalClock

/**
 * Observed-Remove Set (OR-set): a set that phones can add to and remove from
 * while offline, and still merge to the same result.
 *
 * How it works:
 * - Every add gives the element a unique *tag* (a fresh HLC timestamp).
 * - A remove deletes only the tags it has *observed* (seen) for that element,
 *   and remembers them as *tombstones*, so a merge cannot bring them back.
 * - An element is in the set while it still has at least one live tag.
 *
 * So an add that the remover never saw survives ("add wins"), and a removed
 * element does not come back as a zombie when merging with an older copy.
 *
 * Stored in canonical form: [adds] holds only live (non-tombstoned) tags and
 * no empty entries, and everything is sorted. Two sets that know the same adds
 * and removes are therefore equal, and iteration order is the same on every
 * phone (design rule 7).
 *
 * Immutable: add, remove and merge return a new set.
 *
 * Serialized by [OrSetSerializer], which re-checks the invariants on decode.
 */
@Serializable(with = OrSetSerializer::class)
class OrSet<E : Comparable<E>> private constructor(
    /** element -> its live tags. Sorted by element; tag sets sorted. */
    private val adds: Map<E, Set<HlcTimestamp>>,
    /** tags that were removed. They are never deleted (see ADR-004). */
    private val tombstones: Set<HlcTimestamp>,
) {
    /** The elements currently in the set, in sorted order. */
    val elements: Set<E> get() = adds.keys

    /** How many removed tags this set remembers. Grows forever; see ADR-004. */
    val tombstoneCount: Int get() = tombstones.size

    operator fun contains(element: E): Boolean = element in adds

    /** Add [element] with a fresh tag from [clock]. Adding an existing element adds another tag. */
    fun add(element: E, clock: HybridLogicalClock): OrSet<E> {
        val tag = clock.now()
        return build(adds + (element to adds[element].orEmpty() + tag), tombstones)
    }

    /** Remove [element]: tombstone every tag of it that this phone has seen. */
    fun remove(element: E): OrSet<E> {
        val observedTags = adds[element] ?: return this // not here: nothing to remove
        return build(adds - element, tombstones + observedTags)
    }

    /**
     * Combine with another phone's copy: union the adds, union the tombstones,
     * then drop tombstoned tags. Plain unions, so the three CRDT laws hold.
     *
     * @throws DuplicateTagException if one tag is claimed by two different
     *   elements (impossible for honest phones: a bug or a forged record).
     */
    fun merge(other: OrSet<E>): OrSet<E> {
        val allElements = adds.keys + other.adds.keys
        val allAdds = allElements.associateWith { adds[it].orEmpty() + other.adds[it].orEmpty() }
        return build(allAdds, tombstones + other.tombstones)
    }

    override fun equals(other: Any?): Boolean =
        other is OrSet<*> && adds == other.adds && tombstones == other.tombstones

    override fun hashCode(): Int = 31 * adds.hashCode() + tombstones.hashCode()

    override fun toString(): String = "OrSet(adds=$adds, tombstones=$tombstones)"

    /** The raw parts, for the serializer only. */
    internal val addsForSerialization: Map<E, Set<HlcTimestamp>> get() = adds
    internal val tombstonesForSerialization: Set<HlcTimestamp> get() = tombstones

    companion object {
        fun <E : Comparable<E>> empty(): OrSet<E> = OrSet(sortedMapOf(), sortedSetOf())

        /**
         * Rebuild a set from decoded parts. Goes through [build], so bytes from
         * another phone are checked and put into canonical form like any merge.
         */
        internal fun <E : Comparable<E>> fromParts(
            adds: Map<E, Set<HlcTimestamp>>,
            tombstones: Set<HlcTimestamp>,
        ): OrSet<E> = build(adds, tombstones)

        /** Put any adds/tombstones into canonical form, checking the tag invariant. */
        private fun <E : Comparable<E>> build(
            adds: Map<E, Set<HlcTimestamp>>,
            tombstones: Set<HlcTimestamp>,
        ): OrSet<E> {
            val live = sortedMapOf<E, Set<HlcTimestamp>>()
            val ownerOfTag = mutableMapOf<HlcTimestamp, E>() // used for lookups only, never iterated

            for ((element, tags) in adds.toSortedMap()) {
                for (tag in tags) {
                    val previousOwner = ownerOfTag.put(tag, element)
                    if (previousOwner != null && previousOwner != element) {
                        throw DuplicateTagException(tag, previousOwner, element)
                    }
                }
                val liveTags = tags.filterNot { it in tombstones }.toSortedSet()
                if (liveTags.isNotEmpty()) live[element] = liveTags
            }
            return OrSet(live, tombstones.toSortedSet())
        }
    }
}

/** One tag claims two different elements: a bug or a forged record. */
class DuplicateTagException(
    val tag: HlcTimestamp,
    val first: Any?,
    val second: Any?,
) : IllegalStateException("Tag $tag is used for two different elements: '$first' and '$second'")
