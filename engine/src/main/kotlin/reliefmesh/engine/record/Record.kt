package reliefmesh.engine.record

import kotlinx.serialization.Serializable

/**
 * Something phones share: a rescue request, missing person or resource point.
 *
 * Each record is a group of CRDT fields (LWW-registers and OR-sets). Merging
 * two copies merges field by field, and because every field obeys the three
 * CRDT laws, the whole record does too.
 *
 * "sealed" means the only kinds of Record are the ones in this module, so
 * `when (record)` can list them all and the compiler checks none is forgotten.
 */
@Serializable
sealed interface Record {
    val id: RecordId

    /** Send order during sync: SOS records always go first (design rule 3). */
    val priority: Priority

    /**
     * Merge with another copy of the same record, when the caller only knows
     * both are "some Record" (e.g. the sync engine).
     *
     * @throws RecordMismatchException if [other] has a different id or type.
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
}
