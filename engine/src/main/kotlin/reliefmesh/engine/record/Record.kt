package reliefmesh.engine.record

import kotlinx.serialization.Serializable
import reliefmesh.engine.crypto.KeyRing
import reliefmesh.engine.crypto.Signature
import reliefmesh.engine.version.VersionVector

/**
 * Something phones share: a rescue request, missing person or resource point.
 *
 * Each record is a group of CRDT fields (LWW-registers and OR-sets). Merging
 * two copies merges field by field, and because every field obeys the three
 * CRDT laws, the whole record does too.
 *
 * Every write inside a record is signed by the phone that made it, and the
 * [header] by the phone that created it (design rule 4, ADR-008). Edit records
 * through their `with...` methods, which sign; `copy()` does not, and
 * [verify] will reject the result.
 *
 * "sealed" means the only kinds of Record are the ones in this module, so
 * `when (record)` can list them all and the compiler checks none is forgotten.
 */
@Serializable
sealed interface Record {
    val id: RecordId

    /** The creator's signature over the record's type and id. */
    val header: Signature

    /** Send order during sync: SOS records always go first (design rule 3). */
    val priority: Priority

    /**
     * The newest edit from each phone found inside this record. Computed from
     * the timestamps the record already holds, so no edit can forget to update
     * it (ADR-006). Not stored or sent: it is recomputed whenever needed.
     */
    val version: VersionVector

    /**
     * True only if the header and every write are validly signed by the phone
     * each one names, using keys from [keys]. Unknown phone = invalid.
     */
    fun verify(keys: KeyRing): Boolean

    /**
     * Merge with another copy of the same record, when the caller only knows
     * both are "some Record" (e.g. the sync engine).
     *
     * @throws RecordMismatchException if [other] has a different id, type or header.
     */
    fun mergeWith(other: Record): Record
}

enum class Priority { SOS, NORMAL }

/** Tried to merge two records that are not copies of the same record. */
class RecordMismatchException(message: String) : IllegalArgumentException(message)

/** Shared check used by every record type's merge(). */
internal fun requireSameRecord(a: Record, b: Record) {
    if (a.id != b.id) throw RecordMismatchException("Cannot merge different records: ${a.id} vs ${b.id}")
    if (a::class != b::class) {
        throw RecordMismatchException(
            "Record ${a.id} has two types: ${a::class.simpleName} vs ${b::class.simpleName}",
        )
    }
    // Ed25519 is deterministic, so two honest copies carry the identical header.
    if (a.header != b.header) throw RecordMismatchException("Record ${a.id} has two different headers")
}
