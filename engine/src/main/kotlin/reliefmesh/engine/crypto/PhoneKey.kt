package reliefmesh.engine.crypto

import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoNumber
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.PublicKey
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

/**
 * A phone's PUBLIC key, safe to share with everyone. It checks signatures.
 *
 * The phone's id is derived from this key ([nodeId]), so a phone cannot claim
 * another phone's id: it would need a key whose hash matches, which is
 * practically impossible (72 bits, see ADR-008).
 *
 * @property encoded the key in standard X.509 form (44 bytes for Ed25519).
 */
@Serializable
class PhoneKey(@ProtoNumber(1) val encoded: ByteArray) {

    /** First 12 characters of the URL-safe Base64 SHA-256 hash of the key. */
    val nodeId: String by lazy { nodeIdOf(encoded) }

    /** The decoded key, or null if the bytes are not a valid Ed25519 public key. */
    private val publicKey: PublicKey? by lazy {
        try {
            KeyFactory.getInstance(ALGORITHM).generatePublic(X509EncodedKeySpec(encoded))
        } catch (e: Exception) {
            null
        }
    }

    val isValid: Boolean get() = publicKey != null

    /** True only if [signature] was made over exactly [message] by this key's private key. */
    fun verify(message: ByteArray, signature: Signature): Boolean {
        val key = publicKey ?: return false
        if (signature.bytes.size != SIGNATURE_BYTES) return false
        return try {
            java.security.Signature.getInstance(ALGORITHM).run {
                initVerify(key)
                update(message)
                verify(signature.bytes)
            }
        } catch (e: Exception) {
            false
        }
    }

    override fun equals(other: Any?): Boolean = other is PhoneKey && encoded.contentEquals(other.encoded)

    override fun hashCode(): Int = encoded.contentHashCode()

    override fun toString(): String = "PhoneKey($nodeId)"

    companion object {
        const val ALGORITHM = "Ed25519"
        const val SIGNATURE_BYTES = 64
        const val NODE_ID_CHARS = 12

        fun nodeIdOf(encodedKey: ByteArray): String {
            val hash = MessageDigest.getInstance("SHA-256").digest(encodedKey)
            return Base64.getUrlEncoder().withoutPadding().encodeToString(hash).take(NODE_ID_CHARS)
        }
    }
}
