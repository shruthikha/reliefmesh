package reliefmesh.engine.sync

import io.kotest.assertions.withClue
import io.kotest.common.ExperimentalKotest
import io.kotest.matchers.shouldBe
import io.kotest.property.Arb
import io.kotest.property.PropTestConfig
import io.kotest.property.arbitrary.bind
import io.kotest.property.arbitrary.boolean
import io.kotest.property.arbitrary.choice
import io.kotest.property.arbitrary.constant
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import reliefmesh.engine.clock.HlcTimestamp
import reliefmesh.engine.version.VersionVector

/**
 * Hello deltas (ADR-022), the mechanism alone: one phone's [Contact] makes
 * Hellos from a summary and dots that change at random; the peer's [Contact]
 * receives them dropped, reordered and duplicated, and the sender is told
 * "applied" for Hellos the peer applied, and sometimes for ones it never did.
 *
 * Checked: every Hello the receiver applies rebuilds exactly the summary and
 * dots its sender meant; a full Hello is always applied; a delta that cannot
 * be applied is refused (the session then asks for a full Hello, modelled
 * here by the sender resending the same state in full).
 */
class ContactPropertyTest {

    private sealed interface Op {
        /** A writer's summary entry moves forward; dots it now covers go away. */
        data class Grow(val writer: Int, val by: Int) : Op

        /** A new dot: an edit held beyond the summary. */
        data class AddDot(val writer: Int, val ahead: Int) : Op

        /** A dot that stops being one without being covered (its record got a newer edit by the same writer). */
        data class DropDot(val pick: Int) : Op

        data object Send : Op

        /** Deliver one Hello still on the way, chosen at random (so: reordered); [keep] leaves a copy behind (duplicated). */
        data class Deliver(val pick: Int, val keep: Boolean) : Op

        /** The sender learns the peer applied a Hello: one it really applied, or ([honest] false) any it was sent. */
        data class Ack(val pick: Int, val honest: Boolean) : Op

        /** A Hello on the way is lost. */
        data class Lose(val pick: Int) : Op
    }

    private val writers = listOf("writerA00001", "writerB00002", "writerC00003", "writerD00004")
    private val base = 1_800_000_000_000L

    private val ops: Arb<Op> = Arb.choice(
        Arb.bind(Arb.int(writers.indices), Arb.int(1..20)) { w, by -> Op.Grow(w, by) },
        Arb.bind(Arb.int(writers.indices), Arb.int(1..30)) { w, ahead -> Op.AddDot(w, ahead) },
        Arb.int(0..50).let { a -> Arb.bind(a, a) { p, _ -> Op.DropDot(p) } },
        Arb.constant(Op.Send),
        Arb.constant(Op.Send),
        Arb.bind(Arb.int(0..50), Arb.boolean()) { p, keep -> Op.Deliver(p, keep) },
        Arb.bind(Arb.int(0..50), Arb.boolean()) { p, honest -> Op.Ack(p, honest) },
        Arb.int(0..50).let { a -> Arb.bind(a, a) { p, _ -> Op.Lose(p) } },
    )

    @OptIn(ExperimentalKotest::class)
    @Test
    fun `a Hello is applied only as exactly what its sender meant, and otherwise refused`() = runBlocking<Unit> {
        var deltasApplied = 0L
        var refused = 0L
        checkAll(PropTestConfig(iterations = 2_000), Arb.list(ops, 1..60)) { history ->
            val sender = Contact()
            val receiver = Contact()
            // The peer's own first Hello shows it understands deltas, as in a contact's first sync.
            sender.receive(receiver.hello(VersionVector.EMPTY, emptyList()).message)
            val summary = sortedMapOf<String, HlcTimestamp>()
            val dots = sortedSetOf<HlcTimestamp>()
            val meant = HashMap<Int, HelloState>() // seq -> the sender's full state for that Hello
            val onTheWay = mutableListOf<SyncMessage.Hello>()
            val applied = mutableListOf<Int>()

            for (op in history) {
                when (op) {
                    is Op.Grow -> {
                        val w = writers[op.writer]
                        summary[w] = HlcTimestamp((summary[w]?.wallMillis ?: base) + op.by, 0, w)
                        val vv = VersionVector.of(summary.values)
                        dots.removeIf { vv.covers(it) }
                    }
                    is Op.AddDot -> {
                        val w = writers[op.writer]
                        dots += HlcTimestamp((summary[w]?.wallMillis ?: base) + op.ahead, 0, w)
                    }
                    is Op.DropDot -> if (dots.isNotEmpty()) dots.remove(dots.elementAt(op.pick % dots.size))
                    Op.Send -> {
                        val vv = VersionVector.of(summary.values)
                        val out = sender.hello(vv, dots.sortedDescending())
                        withClue("the sender's own record of what it told") {
                            out.told shouldBe HelloState(out.told.seq, vv, dots.sortedDescending())
                        }
                        meant[out.told.seq] = out.told
                        onTheWay += out.message
                    }
                    is Op.Deliver -> if (onTheWay.isNotEmpty()) {
                        val hello = onTheWay[op.pick % onTheWay.size]
                        if (!op.keep) onTheWay.remove(hello)
                        val got = receiver.receive(hello)
                        if (got == null) {
                            withClue("a full Hello is always applied") { (hello.base != 0) shouldBe true }
                            refused++
                            onTheWay += sender.fullHello(meant.getValue(hello.seq)).message
                        } else {
                            withClue("Hello ${hello.seq} (base ${hello.base}) rebuilt exactly as its sender meant") {
                                got shouldBe meant.getValue(hello.seq)
                            }
                            applied += hello.seq
                            if (hello.base != 0) deltasApplied++
                        }
                    }
                    is Op.Ack -> {
                        val pool = if (op.honest) applied else meant.keys.sorted()
                        if (pool.isNotEmpty()) sender.applied(meant.getValue(pool[op.pick % pool.size]))
                    }
                    is Op.Lose -> if (onTheWay.isNotEmpty()) onTheWay.removeAt(op.pick % onTheWay.size)
                }
            }
        }
        println("  CONTACT: $deltasApplied deltas applied, $refused refused")
        assertTrue(deltasApplied > 0, "no delta was ever applied, so the test proves nothing")
        assertTrue(refused > 0, "no delta was ever refused, so the fallback was never tested")
    }

    @Test
    fun `the first Hello of a contact is full, and later ones are deltas once one was applied`() {
        val sender = Contact()
        val receiver = Contact()
        sender.receive(receiver.hello(VersionVector.EMPTY, emptyList()).message)
        fun summary(firstWriterAt: Long) = VersionVector.of(
            listOf(HlcTimestamp(firstWriterAt, 0, writers[0])) + writers.drop(1).map { HlcTimestamp(base, 0, it) },
        )
        val first = sender.hello(summary(base), emptyList())
        assertTrue(first.message.base == 0 && first.message.seq == 1)

        // Not yet known to be applied: still full.
        val second = sender.hello(summary(base + 5), emptyList())
        assertTrue(second.message.base == 0 && second.message.seq == 2)

        receiver.receive(second.message)
        receiver.receive(first.message) // late, older: still applied, but the latest stays seq 2
        sender.applied(second.told)
        val third = sender.hello(summary(base + 9), emptyList())
        assertTrue(third.message.base == 2 && third.message.seq == 3, "a delta on Hello 2")
        assertTrue(third.message.summary.entries.size == 1, "only the changed entry")
        assertTrue(receiver.receive(third.message) == third.told)
    }

    @Test
    fun `no deltas to a phone that never sent a sequence number`() {
        val sender = Contact()
        val oldPhoneHello = SyncMessage.Hello(VersionVector.EMPTY) // seq 0: from before ADR-022
        sender.receive(oldPhoneHello)
        val first = sender.hello(VersionVector.EMPTY, emptyList())
        sender.applied(first.told)

        val next = sender.hello(VersionVector.of(HlcTimestamp(base, 0, "writerA00001")), emptyList())

        assertTrue(next.message.base == 0, "an old phone cannot read a delta")
    }
}
