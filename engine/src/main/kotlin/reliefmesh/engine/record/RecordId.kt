package reliefmesh.engine.record

import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoNumber
import reliefmesh.engine.clock.HlcTimestamp

/**
 * A record's id: the HLC timestamp of the moment it was created.
 *
 * HLC timestamps are unique (they include the phone id and never repeat), so
 * they make perfect ids: no random UUIDs needed, which keeps the simulator
 * deterministic (design rule 7). The creator's phone id comes for free.
 */
@Serializable
data class RecordId(
    @ProtoNumber(1) val createdAt: HlcTimestamp,
) : Comparable<RecordId> {
    /** The phone that created the record. */
    val creator: String get() = createdAt.nodeId

    override fun compareTo(other: RecordId): Int = createdAt.compareTo(other.createdAt)

    override fun toString(): String = "${createdAt.nodeId}@${createdAt.wallMillis}.${createdAt.counter}"
}
