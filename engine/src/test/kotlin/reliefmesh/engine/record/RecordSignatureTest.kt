package reliefmesh.engine.record

import io.kotest.matchers.shouldBe
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import reliefmesh.engine.clock.FakeClock
import reliefmesh.engine.crypto.KeyRing
import reliefmesh.engine.crypto.Signature
import reliefmesh.engine.testAuthor

/**
 * Design rule 4: unsigned, forged or replayed records are rejected.
 * Each test is one attack a malicious phone ("Mallory") could try.
 */
class RecordSignatureTest {
    private val clock = FakeClock(1_800_000_000_000)
    private val alice = phoneAuthor(0, clock)
    private val bob = phoneAuthor(1, clock)
    private val mallory = testAuthor(666, clock)
    private val here = Location.ofDegrees(14.5995, 120.9842)

    /** Keys of the honest phones AND Mallory: Mallory is a known phone, just not a trusted one. */
    private val keys = PHONE_KEYS.apply { add(mallory.identity.publicKey) }

    // ---- honest records verify -------------------------------------------------

    @Test
    fun `every reachable state of every record type verifies`() = runBlocking<Unit> {
        checkAll(rescueRequests) { phones -> phones.forEach { it.verify(PHONE_KEYS) shouldBe true } }
        checkAll(missingPersons) { phones -> phones.forEach { it.verify(PHONE_KEYS) shouldBe true } }
        checkAll(resourcePoints) { phones -> phones.forEach { it.verify(PHONE_KEYS) shouldBe true } }
    }

    // ---- unsigned -----------------------------------------------------------------

    @Test
    fun `an edit made with copy() instead of a signed method is rejected`() {
        val sos = RescueRequest.create(alice, here, 3)
        val unsigned = sos.copy(status = sos.status.set(RescueStatus.RESOLVED, alice.clock))

        assertEquals(Signature.NONE, unsigned.status.signature)
        assertFalse(unsigned.verify(keys))
    }

    @Test
    fun `a record is rejected when the writer's key is unknown`() {
        val sos = RescueRequest.create(alice, here, 3)
        assertFalse(sos.verify(KeyRing()))
    }

    // ---- forged -----------------------------------------------------------------

    @Test
    fun `changing a signed value is detected`() {
        val sos = RescueRequest.create(alice, here, 3)
        val tampered = sos.copy(peopleCount = sos.peopleCount.copy(value = 30))
        assertFalse(tampered.verify(keys))
    }

    @Test
    fun `Mallory cannot mark Alice's SOS resolved in Bob's name`() {
        val sos = RescueRequest.create(alice, here, 3)
        clock.advance(1_000)
        // Mallory makes a real signed edit, then rewrites it to look like Bob's.
        val byMallory = sos.withStatus(RescueStatus.RESOLVED, mallory)
        val forged = byMallory.copy(
            status = byMallory.status.copy(timestamp = byMallory.status.timestamp.copy(nodeId = bob.nodeId)),
        )

        assertTrue(byMallory.verify(keys)) // honest about being Mallory: valid, and traceable to her
        assertFalse(forged.verify(keys)) // pretending to be Bob: rejected
    }

    @Test
    fun `a forged header claiming another creator is rejected`() {
        val real = RescueRequest.create(alice, here, 3)
        val fake = RescueRequest.create(mallory, here, 3)
        assertFalse(fake.copy(header = real.header).verify(keys))
    }

    // ---- replayed / moved -----------------------------------------------------

    @Test
    fun `a signed write moved to another record is rejected`() {
        val first = RescueRequest.create(alice, here, 3).withStatus(RescueStatus.RESOLVED, alice)
        val second = RescueRequest.create(alice, here, 3)

        assertFalse(second.copy(status = first.status).verify(keys))
    }

    @Test
    fun `a signed write moved to another field of the same type is rejected`() {
        val maria = MissingPerson.create(alice, "Maria Lopez", here, 34, "red jacket")
        // name and description are both strings: swap the signed registers.
        val swapped = maria.copy(name = maria.description, description = maria.name)
        assertFalse(swapped.verify(keys))
    }

    @Test
    fun `a signed remove moved to another record is rejected`() {
        val first = RescueRequest.create(alice, here, 3, needs = listOf("water")).withoutNeed("water", bob)
        val second = RescueRequest.create(alice, here, 3)

        assertFalse(second.copy(needs = first.needs).verify(keys))
    }

    @Test
    fun `replaying an old signed copy cannot undo a newer edit`() {
        val open = RescueRequest.create(alice, here, 3)
        clock.advance(1_000)
        val resolved = open.withStatus(RescueStatus.RESOLVED, bob)

        // Mallory re-sends the old, validly signed "OPEN" copy.
        assertTrue(open.verify(keys))
        assertEquals(RescueStatus.RESOLVED, resolved.merge(open).status.value)
    }
}
