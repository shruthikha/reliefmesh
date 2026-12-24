package reliefmesh.engine.sync

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoBuf
import kotlinx.serialization.protobuf.ProtoNumber
import kotlinx.serialization.serializer
import reliefmesh.engine.clock.HlcTimestamp
import reliefmesh.engine.crypto.PhoneKey
import reliefmesh.engine.version.VersionVector

/**
 * The three messages of the sync conversation (ADR-007):
 *
 *     Hello(summary, dots) ->  "this is everything I have seen", and the
 *                              edits I hold beyond that (ADR-021)
 *     Records(...)         ->  records the other side is missing, SOS first,
 *                              plus the public keys needed to check them (ADR-008)
 *     Done                 ->  "that was all of them"
 */
@Serializable
sealed class SyncMessage {

    /**
     * [summary] is a promise (ADR-007): every edit up to it is held. [dots] are
     * single edits held beyond it (ADR-021), a hint only: the peer may skip
     * records made of edits that are promised or listed, and nobody adopts them.
     *
     * Wire format: [dots] is a new field, number 2. A Hello from before ADR-021
     * has no field 2 and decodes with no dots; a Hello with no dots encodes to
     * exactly the old bytes; an older decoder skips field 2, as Protobuf does
     * with any field it does not know.
     */
    @Serializable
    @SerialName("hello")
    class Hello(
        @ProtoNumber(1) val summary: VersionVector,
        @ProtoNumber(2) val dots: List<HlcTimestamp> = emptyList(),
    ) : SyncMessage() {
        companion object {
            /**
             * The Hello for [summary] with as many of [dots], in the order given,
             * as fit in [maxBytes]. Dots that do not fit are left out: the peer
             * then sends those records again, which costs bytes but loses nothing.
             */
            fun fitting(summary: VersionVector, dots: List<HlcTimestamp>, maxBytes: Int = SyncMessageCodec.MAX_MESSAGE_BYTES): Hello {
                fun size(count: Int) = SyncMessageCodec.encode(Hello(summary, dots.subList(0, count))).size
                if (dots.isEmpty() || size(dots.size) <= maxBytes) return Hello(summary, dots)
                // The largest count that fits: binary search, since size grows with count.
                var low = 0
                var high = dots.size
                while (low < high) {
                    val mid = (low + high + 1) / 2
                    if (size(mid) <= maxBytes) low = mid else high = mid - 1
                }
                return Hello(summary, dots.subList(0, low).toList())
            }
        }
    }

    /** Encoded records (RecordCodec bytes) and the public keys of every phone that wrote in them. */
    @Serializable
    @SerialName("records")
    class Records(
        @ProtoNumber(1) val records: List<EncodedRecord>,
        @ProtoNumber(2) val keys: List<PhoneKey> = emptyList(),
    ) : SyncMessage()

    @Serializable
    @SerialName("done")
    data object Done : SyncMessage()
}

/** One record's bytes, as produced by RecordCodec. */
@Serializable
class EncodedRecord(@ProtoNumber(1) val bytes: ByteArray)

object SyncMessageCodec {
    /** Nearby Connections byte payloads are capped at 32 KB (CLAUDE.md). */
    const val MAX_MESSAGE_BYTES = 32 * 1024

    private val serializer = serializer<SyncMessage>()

    fun encode(message: SyncMessage): ByteArray = ProtoBuf.encodeToByteArray(serializer, message)

    /** @throws kotlinx.serialization.SerializationException for bytes that are not a sync message. */
    fun decode(bytes: ByteArray): SyncMessage = ProtoBuf.decodeFromByteArray(serializer, bytes)
}
