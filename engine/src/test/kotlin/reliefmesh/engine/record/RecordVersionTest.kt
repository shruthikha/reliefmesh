package reliefmesh.engine.record

import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import io.kotest.property.Arb
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.int
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import reliefmesh.engine.clock.FakeClock
import reliefmesh.engine.clock.HybridLogicalClock

/**
 * A record's version must notice EVERY edit, or delta sync (step 1.7) would
 * never send that edit. These tests guard against a field missing from
 * `version`, and against a change that leaves no timestamp.
 */
class RecordVersionTest {
    private val clock = FakeClock(1_800_000_000_000)
    private val phoneA = HybridLogicalClock(clock, "pA")
    private val phoneB = HybridLogicalClock(clock, "pB")
    private val home = Location.ofDegrees(14.5995, 120.9842)

    @Test
    fun `a new record's version is just its creator`() {
        val sos = RescueRequest.create(phoneA, home, 2)
        assertEquals(setOf("pA"), sos.version.writers)
    }

    @Test
    fun `an edit by another phone appears in the version`() {
        val sos = RescueRequest.create(phoneA, home, 2)
        val edited = sos.copy(status = sos.status.set(RescueStatus.IN_PROGRESS, phoneB))
        assertEquals(setOf("pA", "pB"), edited.version.writers)
    }

    @Test
    fun `a remove appears in the version - the reason remove() needs a clock`() {
        val sos = RescueRequest.create(phoneA, home, 2, needs = listOf("water"))
        val edited = sos.copy(needs = sos.needs.remove("water", phoneB))
        assertTrue(edited.version["pB"] != null, "phone B's remove must be visible: ${edited.version}")
    }

    @Test
    fun `an edit always beats the value it replaces, even from a phone that is behind`() {
        val sos = RescueRequest.create(phoneA, home, 2)
        // Phone C's clock is 10 minutes behind and has never seen this record.
        val phoneC = HybridLogicalClock(FakeClock(clock.timeMillis - 600_000), "pC")

        val edited = sos.copy(status = sos.status.set(RescueStatus.RESOLVED, phoneC))

        assertEquals(RescueStatus.RESOLVED, sos.merge(edited).status.value)
    }

    @Test
    fun `every RescueRequest edit raises the editing phone's version entry`() = runBlocking<Unit> {
        checkEveryEditIsVisible(rescueRequests, rescueEdits)
    }

    @Test
    fun `every MissingPerson edit raises the editing phone's version entry`() = runBlocking<Unit> {
        checkEveryEditIsVisible(missingPersons, personEdits)
    }

    @Test
    fun `every ResourcePoint edit raises the editing phone's version entry`() = runBlocking<Unit> {
        checkEveryEditIsVisible(resourcePoints, resourceEdits)
    }

    /**
     * Take a random reachable state, let a random phone make a random edit,
     * and check the version moved forward for that phone. An edit that
     * changes nothing (removing an absent item) is allowed to leave it alone.
     */
    private suspend fun <T : Record> checkEveryEditIsVisible(states: Arb<List<T>>, edits: List<Edit<T>>) {
        checkAll(states, Arb.element(edits), Arb.int(0 until PHONES)) { phones, edit, p ->
            val before = phones[p]
            val editor = HybridLogicalClock(FakeClock(1_800_000_000_000), PHONE_IDS[p])
            // A real phone's clock has seen everything it stores (its own past
            // edits, and every record received; step 1.7 does this on sync).
            before.version.entries.forEach { editor.receive(it) }
            val after = edit.apply(before, editor)

            if (after != before) {
                val old = before.version[PHONE_IDS[p]]
                val new = after.version[PHONE_IDS[p]]
                withClue("edit '$edit' by ${PHONE_IDS[p]}: version $old -> $new") {
                    (new != null && (old == null || new > old)) shouldBe true
                }
            }
        }
    }
}
