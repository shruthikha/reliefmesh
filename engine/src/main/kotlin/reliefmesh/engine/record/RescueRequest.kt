package reliefmesh.engine.record

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoNumber
import reliefmesh.engine.clock.HybridLogicalClock
import reliefmesh.engine.crdt.LwwRegister
import reliefmesh.engine.crdt.OrSet
import reliefmesh.engine.version.VersionVector

/**
 * An SOS: people who need rescuing at a location. Always sent first.
 *
 * Field numbers (@ProtoNumber) must never change or be reused (ADR-005).
 */
@Serializable
@SerialName("sos")
data class RescueRequest(
    @ProtoNumber(1) override val id: RecordId,
    @ProtoNumber(2) val location: LwwRegister<Location>,
    @ProtoNumber(3) val peopleCount: LwwRegister<Int>,
    /** What is needed, e.g. "insulin", "stretcher". An OR-set: adds from every phone are kept. */
    @ProtoNumber(4) val needs: OrSet<String>,
    @ProtoNumber(5) val status: LwwRegister<RescueStatus>,
    /** Free text, e.g. "2nd floor, back window". */
    @ProtoNumber(6) val note: LwwRegister<String>,
) : Record {

    override val priority: Priority get() = Priority.SOS

    override val version: VersionVector
        get() = VersionVector.of(
            listOf(id.createdAt, location.timestamp, peopleCount.timestamp, status.timestamp, note.timestamp) +
                needs.timestamps,
        )

    fun merge(other: RescueRequest): RescueRequest {
        requireSameRecord(this, other)
        return RescueRequest(
            id = id,
            location = location.merge(other.location),
            peopleCount = peopleCount.merge(other.peopleCount),
            needs = needs.merge(other.needs),
            status = status.merge(other.status),
            note = note.merge(other.note),
        )
    }

    override fun mergeWith(other: Record): Record =
        merge(other as? RescueRequest ?: throw RecordMismatchException("${other.id} is not a RescueRequest"))

    companion object {
        /** A new SOS created on this phone. All fields share the creation timestamp. */
        fun create(
            clock: HybridLogicalClock,
            location: Location,
            peopleCount: Int,
            note: String = "",
            needs: List<String> = emptyList(),
        ): RescueRequest {
            val createdAt = clock.now()
            return RescueRequest(
                id = RecordId(createdAt),
                location = LwwRegister(location, createdAt),
                peopleCount = LwwRegister(peopleCount, createdAt),
                needs = needs.fold(OrSet.empty()) { set, need -> set.add(need, clock) },
                status = LwwRegister(RescueStatus.OPEN, createdAt),
                note = LwwRegister(note, createdAt),
            )
        }
    }
}

/** Encoded by position (0, 1, 2...): only ever add new values at the END (ADR-005). */
@Serializable
enum class RescueStatus { OPEN, IN_PROGRESS, RESOLVED }
