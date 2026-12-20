package reliefmesh.engine.record

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoNumber
import reliefmesh.engine.clock.HybridLogicalClock
import reliefmesh.engine.crdt.LwwRegister
import reliefmesh.engine.version.VersionVector

/**
 * A person someone is looking for.
 *
 * Field numbers (@ProtoNumber) must never change or be reused (ADR-005).
 */
@Serializable
@SerialName("person")
data class MissingPerson(
    @ProtoNumber(1) override val id: RecordId,
    @ProtoNumber(2) val name: LwwRegister<String>,
    /** Approximate age in years, or [UNKNOWN_AGE]. */
    @ProtoNumber(3) val age: LwwRegister<Int>,
    /** Free text, e.g. "red jacket, walks with a cane". */
    @ProtoNumber(4) val description: LwwRegister<String>,
    @ProtoNumber(5) val lastSeen: LwwRegister<Location>,
    @ProtoNumber(6) val status: LwwRegister<PersonStatus>,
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

    fun merge(other: MissingPerson): MissingPerson {
        requireSameRecord(this, other)
        return MissingPerson(
            id = id,
            name = name.merge(other.name),
            age = age.merge(other.age),
            description = description.merge(other.description),
            lastSeen = lastSeen.merge(other.lastSeen),
            status = status.merge(other.status),
        )
    }

    override fun mergeWith(other: Record): Record =
        merge(other as? MissingPerson ?: throw RecordMismatchException("${other.id} is not a MissingPerson"))

    companion object {
        const val UNKNOWN_AGE = -1

        /** A new missing-person report created on this phone. */
        fun create(
            clock: HybridLogicalClock,
            name: String,
            lastSeen: Location,
            age: Int = UNKNOWN_AGE,
            description: String = "",
        ): MissingPerson {
            val createdAt = clock.now()
            return MissingPerson(
                id = RecordId(createdAt),
                name = LwwRegister(name, createdAt),
                age = LwwRegister(age, createdAt),
                description = LwwRegister(description, createdAt),
                lastSeen = LwwRegister(lastSeen, createdAt),
                status = LwwRegister(PersonStatus.MISSING, createdAt),
            )
        }
    }
}

/** Encoded by position (0, 1, 2...): only ever add new values at the END (ADR-005). */
@Serializable
enum class PersonStatus { MISSING, FOUND_SAFE, FOUND_INJURED, DECEASED }
