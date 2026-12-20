package reliefmesh.engine.crdt

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import reliefmesh.engine.clock.FakeClock
import reliefmesh.engine.clock.HlcTimestamp
import reliefmesh.engine.clock.HybridLogicalClock

/** Example-based tests: specific situations we can describe in words. */
class LwwRegisterTest {

    @Test
    fun `the later write wins`() {
        val older = LwwRegister("missing", HlcTimestamp(1_000, 0, "A"))
        val newer = LwwRegister("found", HlcTimestamp(2_000, 0, "B"))

        assertEquals("found", older.merge(newer).value)
        assertEquals("found", newer.merge(older).value)
    }

    @Test
    fun `merge does not change either input`() {
        val a = LwwRegister("missing", HlcTimestamp(1_000, 0, "A"))
        val b = LwwRegister("found", HlcTimestamp(2_000, 0, "B"))

        a.merge(b)

        assertEquals("missing", a.value)
        assertEquals("found", b.value)
    }

    @Test
    fun `merging the same write twice changes nothing`() {
        val a = LwwRegister("missing", HlcTimestamp(1_000, 0, "A"))
        val sameWriteReceivedAgain = a.copy()

        assertSame(a, a.merge(sameWriteReceivedAgain))
    }

    @Test
    fun `two different values with the same timestamp are refused`() {
        val real = LwwRegister("missing", HlcTimestamp(1_000, 0, "A"))
        val forged = LwwRegister("found", HlcTimestamp(1_000, 0, "A"))

        assertThrows<ConflictingWriteException> { real.merge(forged) }
    }

    @Test
    fun `the Maria story across two phones with skewed clocks`() {
        val clockA = FakeClock(36_005_000) // 5 s fast
        val clockB = FakeClock(36_000_000)
        val phoneA = HybridLogicalClock(clockA, "A")
        val phoneB = HybridLogicalClock(clockB, "B")

        // A creates the field; B receives it one real second later.
        val onA = LwwRegister.create("missing", phoneA)
        clockB.advance(1_000)
        phoneB.receive(onA.timestamp)

        // B edits after seeing A's write.
        val onB = onA.set("found", phoneB)

        // Whichever phone merges, both agree on "found".
        assertEquals("found", onA.merge(onB).value)
        assertEquals("found", onB.merge(onA).value)
    }
}
