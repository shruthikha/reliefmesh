package reliefmesh.engine.clock

import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoNumber

/**
 * One Hybrid Logical Clock timestamp: (wall time, counter, node id).
 *
 * Timestamps are compared field by field:
 * 1. [wallMillis]: roughly when the event happened,
 * 2. [counter]: breaks ties between events with the same wall time,
 * 3. [nodeId]: breaks the last possible tie, so two different phones
 *    never produce equal timestamps.
 *
 * This gives a *total order*: for any two timestamps, one is clearly bigger.
 * That is what lets "the later edit wins" pick the same winner on every phone.
 *
 * The @ProtoNumber values identify each field in the Protobuf bytes (ADR-005).
 * Never change or reuse them: phones running older app versions rely on them.
 */
@Serializable
data class HlcTimestamp(
    @ProtoNumber(1) val wallMillis: Long,
    @ProtoNumber(2) val counter: Int,
    @ProtoNumber(3) val nodeId: String,
) : Comparable<HlcTimestamp> {

    init {
        require(counter >= 0) { "counter must not be negative, was $counter" }
    }

    override fun compareTo(other: HlcTimestamp): Int =
        compareValuesBy(this, other, { it.wallMillis }, { it.counter }, { it.nodeId })

    override fun toString(): String = "($wallMillis, $counter, $nodeId)"
}
