package reliefmesh.engine.record

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoNumber
import reliefmesh.engine.clock.HybridLogicalClock
import reliefmesh.engine.crdt.LwwRegister
import reliefmesh.engine.crdt.OrSet
import reliefmesh.engine.version.VersionVector

/**
 * A place offering help: water, food, shelter or medical care.
 *
 * Field numbers (@ProtoNumber) must never change or be reused (ADR-005).
 */
@Serializable
@SerialName("resource")
data class ResourcePoint(
    @ProtoNumber(1) override val id: RecordId,
    @ProtoNumber(2) val kind: LwwRegister<ResourceKind>,
    @ProtoNumber(3) val name: LwwRegister<String>,
    @ProtoNumber(4) val location: LwwRegister<Location>,
    /** What is available right now. An OR-set: "add wins" keeps new deliveries. */
    @ProtoNumber(5) val supplies: OrSet<String>,
    @ProtoNumber(6) val open: LwwRegister<Boolean>,
) : Record {

    override val priority: Priority get() = Priority.NORMAL

    override val version: VersionVector
        get() = VersionVector.of(
            listOf(id.createdAt, kind.timestamp, name.timestamp, location.timestamp, open.timestamp) +
                supplies.timestamps,
        )

    fun merge(other: ResourcePoint): ResourcePoint {
        requireSameRecord(this, other)
        return ResourcePoint(
            id = id,
            kind = kind.merge(other.kind),
            name = name.merge(other.name),
            location = location.merge(other.location),
            supplies = supplies.merge(other.supplies),
            open = open.merge(other.open),
        )
    }

    override fun mergeWith(other: Record): Record =
        merge(other as? ResourcePoint ?: throw RecordMismatchException("${other.id} is not a ResourcePoint"))

    companion object {
        /** A new resource point created on this phone. */
        fun create(
            clock: HybridLogicalClock,
            kind: ResourceKind,
            name: String,
            location: Location,
            supplies: List<String> = emptyList(),
        ): ResourcePoint {
            val createdAt = clock.now()
            return ResourcePoint(
                id = RecordId(createdAt),
                kind = LwwRegister(kind, createdAt),
                name = LwwRegister(name, createdAt),
                location = LwwRegister(location, createdAt),
                supplies = supplies.fold(OrSet.empty()) { set, item -> set.add(item, clock) },
                open = LwwRegister(true, createdAt),
            )
        }
    }
}

/** Encoded by position (0, 1, 2...): only ever add new values at the END (ADR-005). */
@Serializable
enum class ResourceKind { WATER, FOOD, SHELTER, MEDICAL }
