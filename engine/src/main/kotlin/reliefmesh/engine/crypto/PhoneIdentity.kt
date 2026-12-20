package reliefmesh.engine.crypto

import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.spec.NamedParameterSpec

/**
 * A phone's key pair. The PRIVATE key never leaves the phone and signs every
 * edit the phone makes; the [publicKey] is shared so others can check them.
 *
 * Uses Ed25519, built into Java (no extra library). Ed25519 signatures are
 * deterministic: the same key and message always give the same signature,
 * which keeps the simulator reproducible (design rule 7).
 */
class PhoneIdentity private constructor(
    private val privateKey: PrivateKey,
    val publicKey: PhoneKey,
) {
    /** This phone's id, derived from its public key. */
    val nodeId: String get() = publicKey.nodeId

    fun sign(message: ByteArray): Signature {
        val signer = java.security.Signature.getInstance(PhoneKey.ALGORITHM)
        signer.initSign(privateKey)
        signer.update(message)
        return Signature(signer.sign())
    }

    override fun toString(): String = "PhoneIdentity($nodeId)"

    companion object {
        /** A new random identity, for a real phone. */
        fun generate(): PhoneIdentity = fromRandom(SecureRandom())

        /**
         * The same identity every time for the same [seed]. For tests and the
         * simulator only: anyone who knows the seed can recreate the private key.
         */
        fun fromSeed(seed: Long): PhoneIdentity {
            val random = SecureRandom.getInstance("SHA1PRNG")
            random.setSeed(seed) // seeding before first use makes SHA1PRNG fully deterministic
            return fromRandom(random)
        }

        private fun fromRandom(random: SecureRandom): PhoneIdentity {
            val generator = KeyPairGenerator.getInstance(PhoneKey.ALGORITHM)
            generator.initialize(NamedParameterSpec.ED25519, random)
            val pair = generator.generateKeyPair()
            return PhoneIdentity(pair.private, PhoneKey(pair.public.encoded))
        }
    }
}
