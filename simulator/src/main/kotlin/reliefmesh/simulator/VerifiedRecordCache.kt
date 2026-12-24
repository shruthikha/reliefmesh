package reliefmesh.simulator

import reliefmesh.engine.crypto.KeyRing
import reliefmesh.engine.record.Record
import reliefmesh.engine.sync.RecordVerifier
import java.util.concurrent.ConcurrentHashMap

/**
 * Remembers records whose signatures all checked out, so the simulator checks
 * each distinct record once instead of on every phone it reaches (ADR-018).
 *
 * Why the answer is the same: a record's signatures check out or not depending
 * only on its exact bytes and its signers' public keys. A phone id is derived
 * from its key (ADR-008), so every phone that knows a signer's id knows the
 * same key. A remembered "valid" is therefore what any phone holding all the
 * signers' keys would compute. A phone missing one of those keys still gets
 * "invalid", as it would without the cache. Only "valid" is remembered; forged
 * or junk records are checked every time.
 *
 * The simulator does not model phone CPU time, so a run with the cache is the
 * same run as one without; a test compares their CSV output. Phones never use
 * this: they check every signature (RecordVerifier.DIRECT).
 *
 * Thread-safe: worker threads check records at the same time (ADR-014).
 */
class VerifiedRecordCache : RecordVerifier {
    /** Bytes compared by content, not by array identity. */
    private class Key(val bytes: ByteArray) {
        private val hash = bytes.contentHashCode()

        override fun hashCode(): Int = hash

        override fun equals(other: Any?): Boolean = other is Key && bytes.contentEquals(other.bytes)
    }

    private val valid: MutableSet<Key> = ConcurrentHashMap.newKeySet()

    /** Distinct records checked in full; for the cost report. */
    val size: Int get() = valid.size

    override fun verify(record: Record, bytes: ByteArray, keys: KeyRing): Boolean {
        val key = Key(bytes)
        if (key in valid) return record.version.writers.all { it in keys }
        val ok = record.verify(keys)
        if (ok) valid += key
        return ok
    }
}
