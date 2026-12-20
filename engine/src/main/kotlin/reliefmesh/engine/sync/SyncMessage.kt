package reliefmesh.engine.sync

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoBuf
import kotlinx.serialization.protobuf.ProtoNumber
import kotlinx.serialization.serializer
import reliefmesh.engine.version.VersionVector

/**
 * The three messages of the sync conversation (ADR-007):
 *
 *     Hello(summary)  ->  "this is everything I have seen"
 *     Records(...)    ->  records the other side is missing, SOS first
 *     Done            ->  "that was all of them"
 */
@Serializable
sealed class SyncMessage {

    @Serializable
    @SerialName("hello")
    class Hello(@ProtoNumber(1) val summary: VersionVector) : SyncMessage()

    /** Encoded records (RecordCodec bytes), so signatures can cover exact bytes later. */
    @Serializable
    @SerialName("records")
    class Records(@ProtoNumber(1) val records: List<EncodedRecord>) : SyncMessage()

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
