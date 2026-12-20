package reliefmesh.engine.crdt

import io.kotest.matchers.shouldBe
import io.kotest.property.Arb
import io.kotest.property.arbitrary.arbitrary
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.long
import io.kotest.property.arbitrary.map
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import reliefmesh.engine.clock.HlcTimestamp
import kotlin.random.Random

/**
 * Property-based tests: the three CRDT laws (design rule 1) must hold for
 * ANY registers, not just examples we thought of. Kotest generates 1,000
 * random cases per test. If one fails, it shrinks it to the smallest failing
 * input and prints the seed so the failure can be reproduced.
 */
class LwwRegisterLawsTest {

    /**
     * Random timestamps from deliberately SMALL ranges (36 possibilities), so
     * equal wall times and equal counters happen often and the tie-breaking
     * rules get exercised, not just "wall times differ".
     */
    private val timestamps: Arb<HlcTimestamp> = arbitrary {
        HlcTimestamp(
            wallMillis = Arb.long(0L..3L).bind(),
            counter = Arb.int(0..2).bind(),
            nodeId = Arb.element("A", "B", "C").bind(),
        )
    }

    /**
     * Random registers. The value is derived from the timestamp because in a
     * real mesh one timestamp always belongs to exactly one write (see the
     * invariant in LwwRegister). Equal timestamps therefore mean the same write
     * received twice, which is exactly the idempotence case.
     */
    private val registers: Arb<LwwRegister<String>> =
        timestamps.map { ts -> LwwRegister("value written at $ts", ts) }

    @Test
    fun `merge is commutative`() = runBlocking<Unit> {
        checkAll(registers, registers) { a, b ->
            a.merge(b) shouldBe b.merge(a)
        }
    }

    @Test
    fun `merge is associative`() = runBlocking<Unit> {
        checkAll(registers, registers, registers) { a, b, c ->
            a.merge(b).merge(c) shouldBe a.merge(b.merge(c))
        }
    }

    @Test
    fun `merge is idempotent`() = runBlocking<Unit> {
        checkAll(registers) { a ->
            a.merge(a) shouldBe a
        }
    }

    /**
     * What the three laws buy us: phones receiving the same edits in any order
     * all end up with the edit that has the biggest timestamp.
     */
    @Test
    fun `merging in any order picks the write with the biggest timestamp`() = runBlocking<Unit> {
        checkAll(Arb.list(registers, 1..10), Arb.long()) { writes, shuffleSeed ->
            val arrivalOrder = writes.shuffled(Random(shuffleSeed))

            val result = arrivalOrder.reduce { acc, next -> acc.merge(next) }

            result shouldBe writes.maxBy { it.timestamp }
        }
    }
}
