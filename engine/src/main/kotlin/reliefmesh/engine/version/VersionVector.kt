package reliefmesh.engine.version

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.protobuf.ProtoNumber
import reliefmesh.engine.clock.HlcTimestamp

/**
 * A version vector: for each phone that wrote something, the latest edit from
 * that phone that has been seen.
 *
 *     { pA: (10:03, 0, pA),  pB: (10:07, 2, pB) }
 *
 * Entries are HLC timestamps, which already increase forever on each phone, so
 * no separate edit counter is needed (ADR-006). Only phones that wrote appear
 * ("writer devices only", design rule 3), so the vector stays small.
 *
 * Merging takes the newest entry per phone. That is commutative, associative
 * and idempotent, so a version vector is itself a small CRDT.
 *
 * Immutable and sorted by phone id, so encoding and iteration are deterministic.
 */
@Serializable(with = VersionVectorSerializer::class)
class VersionVector private constructor(
    /** phone id -> that phone's latest seen edit. Every value's nodeId equals its key. */
    private val latest: Map<String, HlcTimestamp>,
) {
    /** The phones that have an entry. */
    val writers: Set<String> get() = latest.keys

    /** All entries, sorted by phone id. */
    val entries: Collection<HlcTimestamp> get() = latest.values

    /** The latest seen edit from [nodeId], or null if none was seen. */
    operator fun get(nodeId: String): HlcTimestamp? = latest[nodeId]

    fun isEmpty(): Boolean = latest.isEmpty()

    /** True if the edit with [timestamp] (or a later one from the same phone) has been seen. */
    fun covers(timestamp: HlcTimestamp): Boolean {
        val seen = latest[timestamp.nodeId] ?: return false
        return seen >= timestamp
    }

    /** This vector after also seeing [timestamp]. */
    fun withSeen(timestamp: HlcTimestamp): VersionVector =
        if (covers(timestamp)) this else VersionVector((latest + (timestamp.nodeId to timestamp)).toSortedMap())

    /** Newest entry per phone from both vectors. */
    fun merge(other: VersionVector): VersionVector = of(entries + other.entries)

    /**
     * Phones whose latest edit here is newer than in [other]: [other] is
     * missing edits from these phones. This is what delta sync (step 1.7) asks.
     */
    fun newerThan(other: VersionVector): Set<String> =
        latest.values.filterNot { other.covers(it) }.map { it.nodeId }.toSortedSet()

    /** How this vector's knowledge relates to [other]'s. */
    fun compare(other: VersionVector): Causality {
        val thisAhead = newerThan(other).isNotEmpty()
        val otherAhead = other.newerThan(this).isNotEmpty()
        return when {
            thisAhead && otherAhead -> Causality.CONCURRENT
            thisAhead -> Causality.AFTER
            otherAhead -> Causality.BEFORE
            else -> Causality.EQUAL
        }
    }

    override fun equals(other: Any?): Boolean = other is VersionVector && latest == other.latest

    override fun hashCode(): Int = latest.hashCode()

    override fun toString(): String =
        latest.values.joinToString(prefix = "{", postfix = "}") { "${it.nodeId}: (${it.wallMillis}, ${it.counter})" }

    companion object {
        val EMPTY = VersionVector(sortedMapOf())

        /** The vector that has seen exactly these edits: the newest timestamp per phone. */
        fun of(timestamps: Iterable<HlcTimestamp>): VersionVector {
            val latest = sortedMapOf<String, HlcTimestamp>()
            for (ts in timestamps) {
                val current = latest[ts.nodeId]
                if (current == null || ts > current) latest[ts.nodeId] = ts
            }
            return VersionVector(latest)
        }

        fun of(vararg timestamps: HlcTimestamp): VersionVector = of(timestamps.asList())
    }
}

/** How two version vectors (two states of knowledge) relate. */
enum class Causality {
    /** Same knowledge. */
    EQUAL,

    /** This has seen less: everything in it is also in the other. */
    BEFORE,

    /** This has seen more: it includes everything in the other. */
    AFTER,

    /** Each has seen edits the other has not: they must merge. */
    CONCURRENT,
}

/** Encoded as a sorted list of timestamps (each already names its phone). */
class VersionVectorSerializer : KSerializer<VersionVector> {
    private val surrogateSerializer = VersionVectorSurrogate.serializer()
    override val descriptor: SerialDescriptor = surrogateSerializer.descriptor

    override fun serialize(encoder: Encoder, value: VersionVector) =
        encoder.encodeSerializableValue(surrogateSerializer, VersionVectorSurrogate(value.entries.toList()))

    override fun deserialize(decoder: Decoder): VersionVector =
        VersionVector.of(decoder.decodeSerializableValue(surrogateSerializer).latest)
}

@Serializable
internal class VersionVectorSurrogate(
    @ProtoNumber(1) val latest: List<HlcTimestamp>,
)
