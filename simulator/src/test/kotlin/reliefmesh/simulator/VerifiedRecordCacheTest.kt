package reliefmesh.simulator

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import reliefmesh.engine.crypto.KeyRing
import reliefmesh.engine.record.Location
import reliefmesh.engine.record.RecordCodec
import reliefmesh.engine.record.RescueRequest

class VerifiedRecordCacheTest {
    private val here = Location.ofDegrees(14.5995, 120.9842)
    private val scheduler = Scheduler()
    private val alice = SimPhone(1, scheduler)
    private val bob = SimPhone(2, scheduler)
    private val sos = RescueRequest.create(alice.replica.author, here, 2)
    private val aliceKey = alice.replica.author.identity.publicKey

    @Test
    fun `a valid record is remembered and stays valid`() {
        val cache = VerifiedRecordCache()
        val bytes = RecordCodec.encode(sos)
        assertTrue(cache.verify(sos, bytes, KeyRing.of(aliceKey)))
        assertEquals(1, cache.size)
        assertTrue(cache.verify(RecordCodec.decode(bytes), bytes.copyOf(), KeyRing.of(aliceKey)), "same bytes, new array")
        assertEquals(1, cache.size)
    }

    @Test
    fun `a phone missing the signer's key still gets invalid after the record was remembered`() {
        val cache = VerifiedRecordCache()
        val bytes = RecordCodec.encode(sos)
        assertTrue(cache.verify(sos, bytes, KeyRing.of(aliceKey)))
        val bobKeys = KeyRing.of(bob.replica.author.identity.publicKey) // does not know Alice
        assertFalse(cache.verify(sos, bytes, bobKeys))
    }

    @Test
    fun `forged bytes are checked, not looked up, and never remembered`() {
        val cache = VerifiedRecordCache()
        assertTrue(cache.verify(sos, RecordCodec.encode(sos), KeyRing.of(aliceKey)))
        val forged = sos.copy(peopleCount = sos.peopleCount.copy(value = 40))
        assertFalse(cache.verify(forged, RecordCodec.encode(forged), KeyRing.of(aliceKey)))
        assertEquals(1, cache.size)
    }
}
