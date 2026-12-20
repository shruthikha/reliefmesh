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
 * An SOS: people who need rescuing at a location. Always sent first.
 *
 * Field numbers (@ProtoNumber) must never change or be reused (ADR-005).
 * Edit only through the `with...` methods, which sign the edit (ADR-008).
 */
@Serializable
@SerialName(RescueRequest.TYPE)
data class RescueRequest(
    @ProtoNumber(1) override val id: RecordId,
    @ProtoNumber(2) val location: LwwRegister<Location>,
    @ProtoNumber(3) val peopleCount: LwwRegister<Int>,
    /** What is needed, e.g. "insulin", "stretcher". An OR-set: adds from every phone are kept. */
    @ProtoNumber(4) val needs: OrSet<String>,
    @ProtoNumber(5) val status: LwwRegister<RescueStatus>,
    /** Free text, e.g. "2nd floor, back window". */
    @ProtoNumber(6) val note: LwwRegister<String>,
    @ProtoNumber(7) override val header: Signature,
) : Record {

    override val priority: Priority get() = Priority.SOS

    override val version: VersionVector
        get() = VersionVector.of(
            listOf(id.createdAt, location.timestamp, peopleCount.timestamp, status.timestamp, note.timestamp) +
                needs.timestamps,
        )

    private val signer: RecordSigner get() = RecordSigner(TYPE, id)

    // ---- signed edits --------------------------------------------------------

    fun withLocation(value: Location, by: Author) =
        copy(location = signer.set(by, LOCATION, Location.serializer(), location, value))

    fun withPeopleCount(value: Int, by: Author) =
        copy(peopleCount = signer.set(by, PEOPLE, Int.serializer(), peopleCount, value))

    fun withStatus(value: RescueStatus, by: Author) =
        copy(status = signer.set(by, STATUS, RescueStatus.serializer(), status, value))

    fun withNote(value: String, by: Author) =
        copy(note = signer.set(by, NOTE, String.serializer(), note, value))

    fun withNeed(item: String, by: Author) =
        copy(needs = signer.add(by, NEEDS, String.serializer(), needs, item))

    fun withoutNeed(item: String, by: Author) =
        copy(needs = signer.remove(by, NEEDS, needs, item))

    override fun verify(keys: KeyRing): Boolean = with(signer) {
        headerValid(keys, header) &&
            valid(keys, LOCATION, Location.serializer(), location) &&
            valid(keys, PEOPLE, Int.serializer(), peopleCount) &&
            valid(keys, NEEDS, String.serializer(), needs) &&
            valid(keys, STATUS, RescueStatus.serializer(), status) &&
            valid(keys, NOTE, String.serializer(), note)
    }

    // ---- merging -------------------------------------------------------------

    fun merge(other: RescueRequest): RescueRequest {
        requireSameRecord(this, other)
        return RescueRequest(
            id = id,
            location = location.merge(other.location),
            peopleCount = peopleCount.merge(other.peopleCount),
            needs = needs.merge(other.needs),
            status = status.merge(other.status),
            note = note.merge(other.note),
            header = header,
        )
    }

    override fun mergeWith(other: Record): Record =
        merge(other as? RescueRequest ?: throw RecordMismatchException("${other.id} is not a RescueRequest"))

    companion object {
        const val TYPE = "sos"

        // Field numbers used in signatures; the same as the @ProtoNumber values above.
        private const val LOCATION = 2
        private const val PEOPLE = 3
        private const val NEEDS = 4
        private const val STATUS = 5
        private const val NOTE = 6

        /** A new SOS created and signed by [by]. All fields share the creation timestamp. */
        fun create(
            by: Author,
            location: Location,
            peopleCount: Int,
            note: String = "",
            needs: List<String> = emptyList(),
        ): RescueRequest {
            val createdAt = by.clock.now()
            val id = RecordId(createdAt)
            val signer = RecordSigner(TYPE, id)
            return RescueRequest(
                id = id,
                location = signer.signedRegister(by, LOCATION, Location.serializer(), location, createdAt),
                peopleCount = signer.signedRegister(by, PEOPLE, Int.serializer(), peopleCount, createdAt),
                needs = needs.fold(OrSet.empty()) { set, need -> signer.add(by, NEEDS, String.serializer(), set, need) },
                status = signer.signedRegister(by, STATUS, RescueStatus.serializer(), RescueStatus.OPEN, createdAt),
                note = signer.signedRegister(by, NOTE, String.serializer(), note, createdAt),
                header = signer.signHeader(by),
            )
        }
    }
}

/** Encoded by position (0, 1, 2...): only ever add new values at the END (ADR-005). */
@Serializable
enum class RescueStatus { OPEN, IN_PROGRESS, RESOLVED }
