package reliefmesh.engine.crypto

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PhoneIdentityTest {
    private val alice = PhoneIdentity.fromSeed(1)
    private val mallory = PhoneIdentity.fromSeed(666)
    private val message = "SOS at (14.59, 120.98), 3 people".toByteArray()

    @Test
    fun `a signature verifies with the signer's public key`() {
        val signature = alice.sign(message)
        assertEquals(64, signature.bytes.size)
        assertTrue(alice.publicKey.verify(message, signature))
    }

    @Test
    fun `a changed message fails verification`() {
        val signature = alice.sign(message)
        val tampered = "SOS at (14.59, 120.98), 9 people".toByteArray()
        assertFalse(alice.publicKey.verify(tampered, signature))
    }

    @Test
    fun `another phone's key does not verify it`() {
        assertFalse(mallory.publicKey.verify(message, alice.sign(message)))
    }

    @Test
    fun `Ed25519 is deterministic - same key and message, same signature`() {
        assertEquals(alice.sign(message), alice.sign(message))
    }

    @Test
    fun `the same seed gives the same identity, different seeds differ`() {
        assertEquals(alice.publicKey, PhoneIdentity.fromSeed(1).publicKey)
        assertNotEquals(alice.nodeId, mallory.nodeId)
    }

    @Test
    fun `the phone id is 12 characters derived from the public key`() {
        assertEquals(12, alice.nodeId.length)
        assertEquals(PhoneKey.nodeIdOf(alice.publicKey.encoded), alice.nodeId)
    }

    @Test
    fun `a key ring files keys under their own id and rejects garbage`() {
        val ring = KeyRing()
        assertTrue(ring.add(alice.publicKey))
        assertFalse(ring.add(PhoneKey(byteArrayOf(1, 2, 3))))

        assertTrue(ring.verify(alice.nodeId, message, alice.sign(message)))
        assertFalse(ring.verify(mallory.nodeId, message, mallory.sign(message))) // unknown phone
    }

    @Test
    fun `an empty or wrong-length signature never verifies`() {
        assertFalse(alice.publicKey.verify(message, Signature.NONE))
        assertFalse(alice.publicKey.verify(message, Signature(ByteArray(64))))
    }
}
