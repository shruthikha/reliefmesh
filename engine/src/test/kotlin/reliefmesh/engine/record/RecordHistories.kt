package reliefmesh.engine.record

import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import io.kotest.property.Arb
import io.kotest.property.arbitrary.bind
import io.kotest.property.arbitrary.choice
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.map
import io.kotest.property.checkAll
import reliefmesh.engine.clock.FakeClock
import reliefmesh.engine.clock.HybridLogicalClock

/*
 * Test helpers: random histories of edits to ONE record on 3 phones.
 *
 * Same idea as OrSetLawsTest: we never build random records directly. Phone A
 * creates the record, every phone starts with a copy, then a random list of
 * edits and syncs is replayed. Only reachable states are produced, and Kotest
 * shrinks a failing history to the shortest one.
 */

/** A named edit. The name is what Kotest prints when a test fails. */
class Edit<T>(private val label: String, val apply: (T, HybridLogicalClock) -> T) {
    override fun toString(): String = label
}

/** One step of a history: a phone edits its copy, or one phone syncs to another. */
sealed interface Step<T> {
    data class Do<T>(val phone: Int, val edit: Edit<T>) : Step<T>
    data class Sync<T>(val from: Int, val to: Int) : Step<T>
}

const val PHONES = 3
private val phoneIds = listOf("pA", "pB", "pC")

/** Random final states of the 3 phones' copies of one record. */
fun <T> phoneHistories(
    create: (HybridLogicalClock) -> T,
    edits: List<Edit<T>>,
    merge: (T, T) -> T,
): Arb<List<T>> {
    val phone = Arb.int(0 until PHONES)
    val step: Arb<Step<T>> = Arb.choice(
        Arb.bind(phone, Arb.element(edits)) { p, e -> Step.Do(p, e) },
        Arb.bind(phone, phone) { from, to -> Step.Sync(from, to) },
    )
    return Arb.list(step, 0..30).map { steps -> replay(steps, create, merge) }
}

private fun <T> replay(steps: List<Step<T>>, create: (HybridLogicalClock) -> T, merge: (T, T) -> T): List<T> {
    val clock = FakeClock(1_800_000_000_000) // around 2027, so timestamps have realistic size
    val hlcs = phoneIds.map { HybridLogicalClock(clock, it) }
    val original = create(hlcs[0])
    val copies = MutableList(PHONES) { original }

    steps.forEachIndexed { i, step ->
        clock.advance((i % 2).toLong()) // sometimes time stands still: counter ties
        when (step) {
            is Step.Do -> copies[step.phone] = step.edit.apply(copies[step.phone], hlcs[step.phone])
            is Step.Sync -> copies[step.to] = merge(copies[step.to], copies[step.from])
        }
    }
    return copies
}

/** The three CRDT laws (design rule 1), checked on random phone states. */
suspend fun <T> checkMergeLaws(states: Arb<List<T>>, merge: (T, T) -> T) {
    checkAll(states) { (a, b, c) ->
        withClue("commutative") { merge(a, b) shouldBe merge(b, a) }
        withClue("associative") { merge(merge(a, b), c) shouldBe merge(a, merge(b, c)) }
        withClue("idempotent") { merge(a, a) shouldBe a }
    }
}
