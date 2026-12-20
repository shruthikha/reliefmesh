package reliefmesh.engine.crdt

import io.kotest.matchers.shouldBe
import io.kotest.property.Arb
import io.kotest.property.arbitrary.bind
import io.kotest.property.arbitrary.choice
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.map
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import reliefmesh.engine.clock.FakeClock
import reliefmesh.engine.clock.HybridLogicalClock

/**
 * Property-based tests for the three CRDT laws (design rule 1).
 *
 * Random OR-sets are not built directly. Instead Kotest generates a random
 * *history* of operations on 3 phones (adds, removes, syncs) and we replay it.
 * This only produces states that real phones could reach, and when a test
 * fails, Kotest shrinks the history to the shortest one that still fails.
 */
class OrSetLawsTest {

    /** One step of a random history. */
    private sealed interface Op {
        data class Add(val phone: Int, val item: String) : Op
        data class Remove(val phone: Int, val item: String) : Op
        data class Sync(val from: Int, val to: Int) : Op
    }

    // Few items and phones, so the same item is often added/removed on several phones.
    private val items = listOf("blankets", "insulin", "water")
    private val phone = Arb.int(0..2)

    private val ops: Arb<Op> = Arb.choice(
        Arb.bind(phone, Arb.element(items)) { p, item -> Op.Add(p, item) },
        Arb.bind(phone, Arb.element(items)) { p, item -> Op.Remove(p, item) },
        Arb.bind(phone, phone) { from, to -> Op.Sync(from, to) },
    )

    /** Replay a history on 3 phones and return each phone's final set. */
    private fun replay(history: List<Op>): List<OrSet<String>> {
        val clock = FakeClock(0)
        val hlcs = listOf("A", "B", "C").map { HybridLogicalClock(clock, it) }
        val sets = MutableList(3) { OrSet.empty<String>() }

        history.forEachIndexed { i, op ->
            clock.advance((i % 2).toLong()) // time sometimes stands still: counter ties
            when (op) {
                is Op.Add -> sets[op.phone] = sets[op.phone].add(op.item, hlcs[op.phone])
                is Op.Remove -> sets[op.phone] = sets[op.phone].remove(op.item, hlcs[op.phone])
                is Op.Sync -> sets[op.to] = sets[op.to].merge(sets[op.from])
            }
        }
        return sets
    }

    private val phoneStates: Arb<List<OrSet<String>>> = Arb.list(ops, 0..40).map(::replay)

    @Test
    fun `merge is commutative`() = runBlocking<Unit> {
        checkAll(phoneStates) { (a, b) ->
            a.merge(b) shouldBe b.merge(a)
        }
    }

    @Test
    fun `merge is associative`() = runBlocking<Unit> {
        checkAll(phoneStates) { (a, b, c) ->
            a.merge(b).merge(c) shouldBe a.merge(b.merge(c))
        }
    }

    @Test
    fun `merge is idempotent`() = runBlocking<Unit> {
        checkAll(phoneStates) { (a) ->
            a.merge(a) shouldBe a
        }
    }

    /** A phone that receives something it already has learns nothing new. */
    @Test
    fun `merging an older copy of yourself changes nothing`() = runBlocking<Unit> {
        checkAll(phoneStates) { (a, b) ->
            val merged = a.merge(b)
            merged.merge(a) shouldBe merged
        }
    }
}
