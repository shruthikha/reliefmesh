package reliefmesh.engine.record

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.protobuf.ProtoNumber
import reliefmesh.engine.crdt.LwwRegister
import reliefmesh.engine.crdt.OrSet
import reliefmesh.engine.crypto.KeyRing
import reliefmesh.engine.crypto.Signature
import reliefmesh.engine.version.VersionVector

/**
 * A place offering help: water, food, shelter or medical care.
 *
 * Field numbers (@ProtoNumber) must never change or be reused (ADR-005).
 * Edit only through the `with...` methods, which sign the edit (ADR-008).
 */
@Serializable
@SerialName(ResourcePoint.TYPE)
data class ResourcePoint(
    @ProtoNumber(1) override val id: RecordId,
    @ProtoNumber(2) val kind: LwwRegister<ResourceKind>,
    @ProtoNumber(3) val name: LwwRegister<String>,
    @ProtoNumber(4) val location: LwwRegister<Location>,
    /** What is available right now. An OR-set: "add wins" keeps new deliveries. */
    @ProtoNumber(5) val supplies: OrSet<String>,
    @ProtoNumber(6) val open: LwwRegister<Boolean>,
    @ProtoNumber(7) override val header: Signature,
) : Record {

    override val priority: Priority get() = Priority.NORMAL

    override val version: VersionVector
        get() = VersionVector.of(
            listOf(id.createdAt, kind.timestamp, name.timestamp, location.timestamp, open.timestamp) +
                supplies.timestamps,
        )

    private val signer: RecordSigner get() = RecordSigner(TYPE, id)

    // ---- signed edits --------------------------------------------------------

    fun withKind(value: ResourceKind, by: Author) =
        copy(kind = signer.set(by, KIND, ResourceKind.serializer(), kind, value))

    fun withName(value: String, by: Author) =
        copy(name = signer.set(by, NAME, String.serializer(), name, value))

    fun withLocation(value: Location, by: Author) =
        copy(location = signer.set(by, LOCATION, Location.serializer(), location, value))

    fun withOpen(value: Boolean, by: Author) =
        copy(open = signer.set(by, OPEN, Boolean.serializer(), open, value))

    fun withSupply(item: String, by: Author) =
        copy(supplies = signer.add(by, SUPPLIES, String.serializer(), supplies, item))

    fun withoutSupply(item: String, by: Author) =
        copy(supplies = signer.remove(by, SUPPLIES, supplies, item))

    override fun verify(keys: KeyRing): Boolean = with(signer) {
        headerValid(keys, header) &&
            valid(keys, KIND, ResourceKind.serializer(), kind) &&
            valid(keys, NAME, String.serializer(), name) &&
            valid(keys, LOCATION, Location.serializer(), location) &&
            valid(keys, SUPPLIES, String.serializer(), supplies) &&
            valid(keys, OPEN, Boolean.serializer(), open)
    }

    // ---- merging -------------------------------------------------------------

    fun merge(other: ResourcePoint): ResourcePoint {
        requireSameRecord(this, other)
        return ResourcePoint(
            id = id,
            kind = kind.merge(other.kind),
            name = name.merge(other.name),
            location = location.merge(other.location),
            supplies = supplies.merge(other.supplies),
            open = open.merge(other.open),
            header = header,
        )
    }

    override fun mergeWith(other: Record): Record =
        merge(other as? ResourcePoint ?: throw RecordMismatchException("${other.id} is not a ResourcePoint"))

    companion object {
        const val TYPE = "resource"

        // Field numbers used in signatures; the same as the @ProtoNumber values above.
        private const val KIND = 2
        private const val NAME = 3
        private const val LOCATION = 4
        private const val SUPPLIES = 5
        private const val OPEN = 6

        /** A new resource point created and signed by [by]. */
        fun create(
            by: Author,
            kind: ResourceKind,
            name: String,
            location: Location,
            supplies: List<String> = emptyList(),
        ): ResourcePoint {
            val createdAt = by.clock.now()
            val id = RecordId(createdAt)
            val signer = RecordSigner(TYPE, id)
            return ResourcePoint(
                id = id,
                kind = signer.signedRegister(by, KIND, ResourceKind.serializer(), kind, createdAt),
                name = signer.signedRegister(by, NAME, String.serializer(), name, createdAt),
                location = signer.signedRegister(by, LOCATION, Location.serializer(), location, createdAt),
                supplies = supplies.fold(OrSet.empty()) { set, item -> signer.add(by, SUPPLIES, String.serializer(), set, item) },
                open = signer.signedRegister(by, OPEN, Boolean.serializer(), true, createdAt),
                header = signer.signHeader(by),
            )
        }
    }
}

/** Encoded by position (0, 1, 2...): only ever add new values at the END (ADR-005). */
@Serializable
enum class ResourceKind { WATER, FOOD, SHELTER, MEDICAL }
