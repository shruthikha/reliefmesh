package reliefmesh.engine.sync

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoBuf
import kotlinx.serialization.protobuf.ProtoNumber
import kotlinx.serialization.serializer
import reliefmesh.engine.crypto.PhoneKey
import reliefmesh.engine.version.VersionVector

/**
 * The three messages of the sync conversation (ADR-007):
 *
 *     Hello(summary)  ->  "this is everything I have seen"
 *     Records(...)    ->  records the other side is missing, SOS first,
 *                         plus the public keys needed to check them (ADR-008)
 *     Done            ->  "that was all of them"
 */
@Serializable
sealed class SyncMessage {

    @Serializable
    @SerialName("hello")
    class Hello(@ProtoNumber(1) val summary: VersionVector) : SyncMessage()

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
