package reliefmesh.engine.record

import kotlinx.serialization.protobuf.ProtoBuf
import kotlinx.serialization.serializer

/**
 * Turns records into bytes and back, using Protocol Buffers (ADR-005).
 *
 * The bytes say which kind of record it is, so [decode] gives back the right
 * class. Encoding is canonical: the same record always gives the same bytes
 * (OR-sets are sorted). Decoding does NOT check signatures; call Record.verify.
 */
object RecordCodec {
    /**
     * Target size of one encoded record (CLAUDE.md non-functional targets).
     * Raised from 1 KB to 2 KB when every edit became signed (ADR-008).
     */
    const val MAX_RECORD_BYTES = 2048

    private val recordSerializer = serializer<Record>()

    fun encode(record: Record): ByteArray = ProtoBuf.encodeToByteArray(recordSerializer, record)

    /**
     * @throws kotlinx.serialization.SerializationException if the bytes are not a valid record.
     * @throws IllegalStateException / IllegalArgumentException if a decoded CRDT breaks its rules.
     */
    fun decode(bytes: ByteArray): Record = ProtoBuf.decodeFromByteArray(recordSerializer, bytes)

    fun sizeOf(record: Record): Int = encode(record).size
}
