package reliefmesh.engine.crypto

/**
 * The public keys a phone knows, looked up by phone id.
 *
 * Keys arrive with sync messages. A key is filed under the id derived from the
 * key itself, so a key can never be registered under another phone's id.
 * Not thread-safe.
 */
class KeyRing {
    private val keys = sortedMapOf<String, PhoneKey>()

    val nodeIds: Set<String> get() = keys.keys

    operator fun get(nodeId: String): PhoneKey? = keys[nodeId]

    operator fun contains(nodeId: String): Boolean = nodeId in keys

    /** Remember [key]. Returns false (and ignores it) if the bytes are not a valid key. */
    fun add(key: PhoneKey): Boolean {
        if (!key.isValid) return false
        keys.putIfAbsent(key.nodeId, key)
        return true
    }

    /** True only if [nodeId]'s key is known and it signed exactly [message]. */
    fun verify(nodeId: String, message: ByteArray, signature: Signature): Boolean =
        keys[nodeId]?.verify(message, signature) ?: false

    companion object {
        fun of(vararg keys: PhoneKey): KeyRing = KeyRing().apply { keys.forEach { add(it) } }
    }
}
