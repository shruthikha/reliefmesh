package reliefmesh.engine.version

import io.kotest.matchers.collections.shouldBeIn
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

/** A version vector is a CRDT too: the three laws, plus how compare() relates to merge(). */
class VersionVectorLawsTest {

    // Small ranges, so equal entries and ties happen often.
    private val timestamps: Arb<HlcTimestamp> = arbitrary {
        HlcTimestamp(Arb.long(0L..4L).bind(), Arb.int(0..1).bind(), Arb.element("pA", "pB", "pC").bind())
    }
    private val vectors: Arb<VersionVector> = Arb.list(timestamps, 0..6).map { VersionVector.of(it) }

    @Test
    fun `merge is commutative, associative and idempotent`() = runBlocking<Unit> {
        checkAll(vectors, vectors, vectors) { a, b, c ->
            a.merge(b) shouldBe b.merge(a)
            a.merge(b).merge(c) shouldBe a.merge(b.merge(c))
            a.merge(a) shouldBe a
        }
    }

    @Test
    fun `a merge has seen at least as much as each side`() = runBlocking<Unit> {
        checkAll(vectors, vectors) { a, b ->
            a.merge(b).compare(a) shouldBeIn listOf(Causality.AFTER, Causality.EQUAL)
            a.merge(b).compare(b) shouldBeIn listOf(Causality.AFTER, Causality.EQUAL)
        }
    }

    @Test
    fun `compare is a mirror image when the sides swap`() = runBlocking<Unit> {
        val mirror = mapOf(
            Causality.BEFORE to Causality.AFTER,
            Causality.AFTER to Causality.BEFORE,
            Causality.EQUAL to Causality.EQUAL,
            Causality.CONCURRENT to Causality.CONCURRENT,
        )
        checkAll(vectors, vectors) { a, b ->
            b.compare(a) shouldBe mirror.getValue(a.compare(b))
            (a.compare(b) == Causality.EQUAL) shouldBe (a == b)
        }
    }

    @Test
    fun `newerThan is exactly what a merge would add`() = runBlocking<Unit> {
        checkAll(vectors, vectors) { a, b ->
            val changedByMerge = b.writers.union(a.writers).filter { b.merge(a)[it] != b[it] }.toSet()
            a.newerThan(b) shouldBe changedByMerge
        }
    }
}
