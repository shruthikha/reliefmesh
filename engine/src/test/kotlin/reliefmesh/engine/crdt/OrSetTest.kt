package reliefmesh.engine.crdt

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import reliefmesh.engine.clock.FakeClock
import reliefmesh.engine.clock.HybridLogicalClock

/** Example-based tests: the supply-list stories from the explanation. */
class OrSetTest {
    private val clock = FakeClock(1_000)
    private val phoneA = HybridLogicalClock(clock, "A")
    private val phoneB = HybridLogicalClock(clock, "B")

    @Test
    fun `add then remove on one phone`() {
        val added = OrSet.empty<String>().add("water", phoneA)
        assertTrue("water" in added)

        val removed = added.remove("water", phoneA)
        assertFalse("water" in removed)
        assertEquals(1, removed.tombstoneCount)
    }

    @Test
    fun `removing a missing element changes nothing`() {
        val set = OrSet.empty<String>().add("water", phoneA)
        assertSame(set, set.remove("insulin", phoneA))
    }

    @Test
    fun `adds on two phones are both kept`() {
        val onA = OrSet.empty<String>().add("torches", phoneA)
        val onB = OrSet.empty<String>().add("insulin", phoneB)

        assertEquals(setOf("insulin", "torches"), onA.merge(onB).elements)
    }

    @Test
    fun `no zombie - a removed element does not come back from an older copy`() {
        val shared = OrSet.empty<String>().add("water", phoneB).add("blankets", phoneB)
        val onA = shared.remove("water", phoneA) // A saw water's tag, then removed it
        val onB = shared // B still has the old copy

        assertEquals(setOf("blankets"), onA.merge(onB).elements)
        assertEquals(setOf("blankets"), onB.merge(onA).elements)
    }

    @Test
    fun `add wins - a concurrent re-add survives a remove that never saw it`() {
        val shared = OrSet.empty<String>().add("water", phoneB)
        val onA = shared.remove("water", phoneA) // removes only the old tag
        val onB = shared.add("water", phoneB) // new delivery: a second, new tag

        assertTrue("water" in onA.merge(onB))
        assertTrue("water" in onB.merge(onA))
    }

    @Test
    fun `an element can be added again after it was removed`() {
        val set = OrSet.empty<String>().add("water", phoneA).remove("water", phoneA).add("water", phoneA)
        assertTrue("water" in set)
    }

    @Test
    fun `elements are in sorted order whatever the insertion order`() {
        val set = OrSet.empty<String>().add("water", phoneA).add("blankets", phoneA).add("insulin", phoneB)
        assertEquals(listOf("blankets", "insulin", "water"), set.elements.toList())
    }

    @Test
    fun `merge refuses one tag claimed by two different elements`() {
        // Two separate "phone A" clocks hand out the same timestamp: this only
        // happens with a bug or a forged record.
        val honest = OrSet.empty<String>().add("water", HybridLogicalClock(FakeClock(5), "A"))
        val forged = OrSet.empty<String>().add("poison", HybridLogicalClock(FakeClock(5), "A"))

        assertThrows<DuplicateTagException> { honest.merge(forged) }
    }
}
