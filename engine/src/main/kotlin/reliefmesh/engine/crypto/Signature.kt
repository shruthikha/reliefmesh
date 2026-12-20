package reliefmesh.engine.crypto

import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoNumber

/**
 * An Ed25519 signature: 64 bytes that prove the holder of a private key
 * approved exactly one message.
 *
 * A plain ByteArray compares by memory address, not content, so it is wrapped
 * here with content-based equals(): two copies of the same signature are equal.
 */
@Serializable
class Signature(@ProtoNumber(1) val bytes: ByteArray) {

    val isEmpty: Boolean get() = bytes.isEmpty()

    override fun equals(other: Any?): Boolean = other is Signature && bytes.contentEquals(other.bytes)

    override fun hashCode(): Int = bytes.contentHashCode()

    override fun toString(): String =
        if (isEmpty) "unsigned" else "sig:" + bytes.take(4).joinToString("") { "%02x".format(it) }

    companion object {
        /** No signature. Used by the plain CRDT types in tests; records always require real ones. */
        val NONE = Signature(ByteArray(0))
    }
}
