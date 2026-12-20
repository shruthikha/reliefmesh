package reliefmesh.engine.record

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.protobuf.ProtoNumber
import reliefmesh.engine.crdt.LwwRegister
import reliefmesh.engine.crypto.KeyRing
import reliefmesh.engine.crypto.Signature
import reliefmesh.engine.version.VersionVector

/**
 * A person someone is looking for.
 *
 * Field numbers (@ProtoNumber) must never change or be reused (ADR-005).
 * Edit only through the `with...` methods, which sign the edit (ADR-008).
 */
@Serializable
@SerialName(MissingPerson.TYPE)
data class MissingPerson(
    @ProtoNumber(1) override val id: RecordId,
    @ProtoNumber(2) val name: LwwRegister<String>,
    /** Approximate age in years, or [UNKNOWN_AGE]. */
    @ProtoNumber(3) val age: LwwRegister<Int>,
    /** Free text, e.g. "red jacket, walks with a cane". */
    @ProtoNumber(4) val description: LwwRegister<String>,
    @ProtoNumber(5) val lastSeen: LwwRegister<Location>,
    @ProtoNumber(6) val status: LwwRegister<PersonStatus>,
    @ProtoNumber(7) override val header: Signature,
) : Record {

    override val priority: Priority get() = Priority.NORMAL

    override val version: VersionVector
        get() = VersionVector.of(
            id.createdAt,
            name.timestamp,
            age.timestamp,
            description.timestamp,
            lastSeen.timestamp,
            status.timestamp,
        )

    private val signer: RecordSigner get() = RecordSigner(TYPE, id)

    // ---- signed edits --------------------------------------------------------

    fun withName(value: String, by: Author) =
        copy(name = signer.set(by, NAME, String.serializer(), name, value))

    fun withAge(value: Int, by: Author) =
        copy(age = signer.set(by, AGE, Int.serializer(), age, value))

    fun withDescription(value: String, by: Author) =
        copy(description = signer.set(by, DESCRIPTION, String.serializer(), description, value))

    fun withLastSeen(value: Location, by: Author) =
        copy(lastSeen = signer.set(by, LAST_SEEN, Location.serializer(), lastSeen, value))

    fun withStatus(value: PersonStatus, by: Author) =
        copy(status = signer.set(by, STATUS, PersonStatus.serializer(), status, value))

    override fun verify(keys: KeyRing): Boolean = with(signer) {
        headerValid(keys, header) &&
            valid(keys, NAME, String.serializer(), name) &&
            valid(keys, AGE, Int.serializer(), age) &&
            valid(keys, DESCRIPTION, String.serializer(), description) &&
            valid(keys, LAST_SEEN, Location.serializer(), lastSeen) &&
            valid(keys, STATUS, PersonStatus.serializer(), status)
    }

    // ---- merging -------------------------------------------------------------

    fun merge(other: MissingPerson): MissingPerson {
        requireSameRecord(this, other)
        return MissingPerson(
            id = id,
            name = name.merge(other.name),
            age = age.merge(other.age),
            description = description.merge(other.description),
            lastSeen = lastSeen.merge(other.lastSeen),
            status = status.merge(other.status),
            header = header,
        )
    }

    override fun mergeWith(other: Record): Record =
        merge(other as? MissingPerson ?: throw RecordMismatchException("${other.id} is not a MissingPerson"))

    companion object {
        const val TYPE = "person"
        const val UNKNOWN_AGE = -1

        // Field numbers used in signatures; the same as the @ProtoNumber values above.
        private const val NAME = 2
        private const val AGE = 3
        private const val DESCRIPTION = 4
        private const val LAST_SEEN = 5
        private const val STATUS = 6

        /** A new missing-person report created and signed by [by]. */
        fun create(
            by: Author,
            name: String,
            lastSeen: Location,
            age: Int = UNKNOWN_AGE,
            description: String = "",
        ): MissingPerson {
            val createdAt = by.clock.now()
            val id = RecordId(createdAt)
            val signer = RecordSigner(TYPE, id)
            return MissingPerson(
                id = id,
                name = signer.signedRegister(by, NAME, String.serializer(), name, createdAt),
                age = signer.signedRegister(by, AGE, Int.serializer(), age, createdAt),
                description = signer.signedRegister(by, DESCRIPTION, String.serializer(), description, createdAt),
                lastSeen = signer.signedRegister(by, LAST_SEEN, Location.serializer(), lastSeen, createdAt),
                status = signer.signedRegister(by, STATUS, PersonStatus.serializer(), PersonStatus.MISSING, createdAt),
                header = signer.signHeader(by),
            )
        }
    }
}

/** Encoded by position (0, 1, 2...): only ever add new values at the END (ADR-005). */
@Serializable
enum class PersonStatus { MISSING, FOUND_SAFE, FOUND_INJURED, DECEASED }
