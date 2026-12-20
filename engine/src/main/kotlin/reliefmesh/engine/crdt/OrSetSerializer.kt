package reliefmesh.engine.crdt

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.protobuf.ProtoNumber
import reliefmesh.engine.clock.HlcTimestamp
import reliefmesh.engine.version.VersionVector

/**
 * Turns an [OrSet] into bytes and back.
 *
 * [OrSet] has a private constructor and invariants, so it cannot be serialized
 * directly. Instead it is copied into a plain "surrogate" class made of lists
 * (which Protobuf handles well), and decoding rebuilds the set through
 * [OrSet.fromParts], which re-checks every invariant. Bytes from another phone
 * are never trusted as-is.
 *
 * Lists are written in the set's sorted order, so the same set always becomes
 * exactly the same bytes (needed for signatures in step 1.8).
 */
class OrSetSerializer<E : Comparable<E>>(
    elementSerializer: KSerializer<E>,
) : KSerializer<OrSet<E>> {

    private val surrogateSerializer = OrSetSurrogate.serializer(elementSerializer)

    override val descriptor: SerialDescriptor = surrogateSerializer.descriptor

    override fun serialize(encoder: Encoder, value: OrSet<E>) {
        val surrogate = OrSetSurrogate(
            entries = value.addsForSerialization.map { (element, tags) -> OrSetEntry(element, tags.toList()) },
            tombstones = value.tombstonesForSerialization.toList(),
            removals = value.removalsForSerialization,
        )
        encoder.encodeSerializableValue(surrogateSerializer, surrogate)
    }

    override fun deserialize(decoder: Decoder): OrSet<E> {
        val surrogate = decoder.decodeSerializableValue(surrogateSerializer)
        val adds = surrogate.entries.associate { it.element to it.tags.toSet() }
        require(adds.size == surrogate.entries.size) { "Duplicate element in encoded OR-set" }
        return OrSet.fromParts(adds, surrogate.tombstones.toSet(), surrogate.removals)
    }
}

/** The plain shape an OR-set is written in. */
@Serializable
internal class OrSetSurrogate<E>(
    @ProtoNumber(1) val entries: List<OrSetEntry<E>>,
    @ProtoNumber(2) val tombstones: List<HlcTimestamp>,
    @ProtoNumber(3) val removals: VersionVector,
)

/** One element with its live tags. */
@Serializable
internal class OrSetEntry<E>(
    @ProtoNumber(1) val element: E,
    @ProtoNumber(2) val tags: List<HlcTimestamp>,
)
