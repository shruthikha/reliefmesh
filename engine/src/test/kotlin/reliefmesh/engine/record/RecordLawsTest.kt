package reliefmesh.engine.record

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test

/**
 * Every record type is a CRDT, so it gets the three law tests (design rule 1).
 * Each run replays 1,000 random 3-phone histories.
 */
class RecordLawsTest {
    @Test
    fun `RescueRequest obeys the CRDT laws`() = runBlocking<Unit> {
        checkMergeLaws(rescueRequests, RescueRequest::merge)
    }

    @Test
    fun `MissingPerson obeys the CRDT laws`() = runBlocking<Unit> {
        checkMergeLaws(missingPersons, MissingPerson::merge)
    }

    @Test
    fun `ResourcePoint obeys the CRDT laws`() = runBlocking<Unit> {
        checkMergeLaws(resourcePoints, ResourcePoint::merge)
    }

    @Test
    fun `mergeWith on the Record interface gives the same result`() = runBlocking<Unit> {
        checkMergeLaws(rescueRequests) { a, b -> a.mergeWith(b) as RescueRequest }
    }
}
