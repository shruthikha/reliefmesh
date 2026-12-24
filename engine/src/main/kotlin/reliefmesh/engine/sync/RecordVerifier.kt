package reliefmesh.engine.sync

import reliefmesh.engine.crypto.KeyRing
import reliefmesh.engine.record.Record

/**
 * Decides whether a received record's signatures all check out (design rule 4).
 *
 * [DIRECT] checks every signature, every time; phones use it. The simulator
 * may plug in one that remembers records already checked (ADR-018): the answer
 * depends only on the record's bytes and its signers' keys, so remembering it
 * gives the same answer faster.
 */
fun interface RecordVerifier {
    /** True only if every signature in [record] (decoded from [bytes]) checks out with [keys]. */
    fun verify(record: Record, bytes: ByteArray, keys: KeyRing): Boolean

    companion object {
        /** Checks every signature, every time. */
        val DIRECT = RecordVerifier { record, _, keys -> record.verify(keys) }
    }
}
