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
import reliefmesh.engine.clock.Clock
import reliefmesh.engine.clock.FakeClock
import reliefmesh.engine.crypto.KeyRing
import reliefmesh.engine.testAuthor
import reliefmesh.engine.testIdentity

/*
 * Test helpers: random histories of edits to ONE record on 3 phones.
 *
 * Same idea as OrSetLawsTest: we never build random records directly. Phone 0
 * creates the record, every phone starts with a copy, then a random list of
 * signed edits and syncs is replayed. Only reachable states are produced, and
 * Kotest shrinks a failing history to the shortest one.
 */

/** A named edit. The name is what Kotest prints when a test fails. */
class Edit<T>(private val label: String, val apply: (T, Author) -> T) {
    override fun toString(): String = label
}

/** One step of a history: a phone edits its copy, or one phone syncs to another. */
sealed interface Step<T> {
    data class Do<T>(val phone: Int, val edit: Edit<T>) : Step<T>
    data class Sync<T>(val from: Int, val to: Int) : Step<T>
}

const val PHONES = 3
private val PHONE_SEEDS = listOf(1L, 2L, 3L)

/** Test phone number [index] (0..2) with a clock reading [clock]. */
fun phoneAuthor(index: Int, clock: Clock): Author = testAuthor(PHONE_SEEDS[index], clock)

/** Phone ids of the 3 test phones. */
val PHONE_IDS: List<String> = PHONE_SEEDS.map { testIdentity(it).nodeId }

/** Public keys of the 3 test phones, for verify(). */
val PHONE_KEYS: KeyRing get() = KeyRing.of(*PHONE_SEEDS.map { testIdentity(it).publicKey }.toTypedArray())

/** Random final states of the 3 phones' copies of one record. */
fun <T> phoneHistories(
    create: (Author) -> T,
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

private fun <T> replay(steps: List<Step<T>>, create: (Author) -> T, merge: (T, T) -> T): List<T> {
    val clock = FakeClock(1_800_000_000_000) // around 2027, so timestamps have realistic size
    val authors = List(PHONES) { phoneAuthor(it, clock) }
    val original = create(authors[0])
    val copies = MutableList(PHONES) { original }

    steps.forEachIndexed { i, step ->
        clock.advance((i % 2).toLong()) // sometimes time stands still: counter ties
        when (step) {
            is Step.Do -> copies[step.phone] = step.edit.apply(copies[step.phone], authors[step.phone])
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
