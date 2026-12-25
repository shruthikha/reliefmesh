package reliefmesh.engine.sync

import io.kotest.assertions.withClue
import io.kotest.common.ExperimentalKotest
import io.kotest.matchers.shouldBe
import io.kotest.property.Arb
import io.kotest.property.PropTestConfig
import io.kotest.property.arbitrary.bind
import io.kotest.property.arbitrary.boolean
import io.kotest.property.arbitrary.choice
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.map
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import reliefmesh.engine.clock.FakeClock
import reliefmesh.engine.record.Location
import reliefmesh.engine.record.MissingPerson
import reliefmesh.engine.record.RecordId
import reliefmesh.engine.record.RescueRequest
import reliefmesh.engine.record.personEdits
import reliefmesh.engine.record.rescueEdits
import reliefmesh.engine.testAuthor

/**
 * Dots in Hello (ADR-021): a phone lists the edits it holds beyond its
 * summary, and the peer skips records made only of edits the phone already
 * has or has promised. Skipping must never lose a record or make phones disagree.
 *
 * Every random history runs in two worlds: one sends dots, the other strips
 * them from every Hello on the way (the protocol before ADR-021). Histories
 * include syncs cut off part way (which leave records held but unpromised, the
 * case dots exist for; SOS and normal records travel in separate messages, so
 * a cut can deliver a writer's newer record without its older one) and two syncs through one phone stepped message by
 * message (so Hellos are sent while records are still arriving).
 *
 * Checked:
 * 1. At every Hello, each record skipped because of the dots is already in the
 *    receiver's copy: merging it in would change nothing.
 * 2. After every step, in both worlds, every summary is a kept promise: if a
 *    phone's summary covers every edit in a record held anywhere, the phone
 *    holds all of that record. The old skip rule relies on this, so a dot that
 *    let a phone adopt a summary while it lacked a record would fail here.
 * 3. After final full syncs, all phones agree and every created record is there.
 * And the dots must really skip something, and send fewer records than the
 * world without them, or the test proves nothing.
 *
 * The two worlds are not compared with each other: a cut drops a sync after a
 * number of messages, and dots send fewer, so the same cut falls at a
 * different point of the protocol in each world; phones then hold different
 * records, and an edit picks its target among the records its phone holds.
 * The world without dots is the control: the same checks pass there too.
 */
class DottedHelloPropertyTest {

    private sealed interface Op {
        /** A new SOS rescue request, or a normal missing-person record (they travel in separate messages). */
        data class Create(val phone: Int, val sos: Boolean) : Op
        data class Edit(val phone: Int, val record: Int, val edit: Int) : Op

        /** A sync between a and b that drops after [cut] deliveries (cut >= 12: runs to the end). */
        data class Sync(val a: Int, val b: Int, val cut: Int) : Op

        /** Syncs a-b and b-c at the same time, one message from each in turn, each with its own cut. */
        data class Overlap(val a: Int, val b: Int, val c: Int, val cutAb: Int, val cutBc: Int) : Op
    }

    private val phones = 4
    private val phone = Arb.int(0 until phones)
    private val cut = Arb.int(0..14)
    private val ops: Arb<Op> = Arb.choice(
        Arb.bind(phone, Arb.boolean()) { p, sos -> Op.Create(p, sos) },
        Arb.bind(phone, Arb.int(0..50), Arb.int(0..50)) { p, r, e -> Op.Edit(p, r, e) },
        Arb.bind(phone, phone, cut) { a, b, k -> Op.Sync(a, b, k) },
        Arb.bind(phone, phone, phone, cut, cut) { a, b, c, k1, k2 -> Op.Overlap(a, b, c, k1, k2) },
    )

    /** What happened across all histories, to show the dots were really exercised. */
    private class Stats {
        var skipped = 0L
        var recordsWithDots = 0L
        var recordsWithoutDots = 0L
    }

    /** One set of phones, with or without dots. Both worlds use the same identities and clock steps. */
    private class World(val withDots: Boolean, val stats: Stats, phones: Int) {
        val clock = FakeClock(1_800_000_000_000)
        val replicas = (1..phones).map { Replica(testAuthor(it.toLong(), clock)) }
    }

    /**
     * A connection between two replicas, delivering one message per [step].
     * In a world without dots it strips them from every Hello. At every Hello it
     * checks that what the dots skip is already in the receiver's copy.
     */
    private class SteppedLink(private val world: World, private val a: Replica, private val b: Replica) {
        private val toA = ArrayDeque<ByteArray>()
        private val toB = ArrayDeque<ByteArray>()
        private val sessionA = SyncSession(a) { bytes, _ -> toB.addLast(onTheWay(bytes)) }
        private val sessionB = SyncSession(b) { bytes, _ -> toA.addLast(onTheWay(bytes)) }
        private var nextToB = true
        var delivered = 0
            private set

        private fun onTheWay(bytes: ByteArray): ByteArray {
            val message = SyncMessageCodec.decode(bytes)
            if (message is SyncMessage.Records) {
                if (world.withDots) world.stats.recordsWithDots += message.records.size else world.stats.recordsWithoutDots += message.records.size
            }
            if (!world.withDots && message is SyncMessage.Hello && message.dots.isNotEmpty()) {
                return SyncMessageCodec.encode(SyncMessage.Hello(message.summary))
            }
            return bytes
        }

        fun start() {
            sessionA.start()
            sessionB.start()
        }

        val idle: Boolean get() = toA.isEmpty() && toB.isEmpty()

        /** Delivers one message, taking turns between directions. False if nothing was waiting. */
        fun step(): Boolean {
            val (queue, session, receiver, sender) = when {
                nextToB && toB.isNotEmpty() || toA.isEmpty() -> Quad(toB, sessionB, b, a)
                else -> Quad(toA, sessionA, a, b)
            }
            val bytes = queue.removeFirstOrNull() ?: return false
            nextToB = queue !== toB
            val message = SyncMessageCodec.decode(bytes)
            if (message is SyncMessage.Hello) checkSkips(hello = message, from = sender, at = receiver)
            session.onMessage(bytes)
            delivered++
            return true
        }

        /** Property 1: every record the dots let [at] skip is already in [from]'s copy. */
        private fun checkSkips(hello: SyncMessage.Hello, from: Replica, at: Replica) {
            val byOldRule = at.missingFor(hello.summary).map { it.id }.toSet()
            val byNewRule = at.missingFor(hello.summary, hello.dots.toSet()).map { it.id }.toSet()
            for (id in byOldRule - byNewRule) {
                val theirs = from[id]
                withClue("record $id skipped because of dots, but the receiver does not hold it") { (theirs != null) shouldBe true }
                withClue("record $id skipped because of dots, but the receiver's copy lacks some of it") {
                    theirs!!.mergeWith(at[id]!!) shouldBe theirs
                }
                world.stats.skipped++
            }
        }
    }

    private data class Quad(val queue: ArrayDeque<ByteArray>, val session: SyncSession, val receiver: Replica, val sender: Replica)

    private fun World.apply(op: Op, created: MutableSet<RecordId>) {
        clock.advance(5)
        when (op) {
            is Op.Create -> {
                val author = replicas[op.phone].author
                val record = if (op.sos) {
                    RescueRequest.create(author, Location.ofDegrees(14.6, 121.0), 2)
                } else {
                    MissingPerson.create(author, "Maria Lopez", Location.ofDegrees(14.6, 121.0), age = 34)
                }
                replicas[op.phone].writeLocal(record)
                created += record.id
            }
            is Op.Edit -> {
                val p = replicas[op.phone]
                if (p.records.isNotEmpty()) {
                    val edited = when (val target = p.records.elementAt(op.record % p.records.size)) {
                        is RescueRequest -> rescueEdits[op.edit % rescueEdits.size].apply(target, p.author).takeIf { it != target }
                        is MissingPerson -> personEdits[op.edit % personEdits.size].apply(target, p.author).takeIf { it != target }
                        else -> null
                    }
                    if (edited != null) p.writeLocal(edited)
                }
            }
            is Op.Sync -> if (op.a != op.b) {
                val link = SteppedLink(this, replicas[op.a], replicas[op.b])
                link.start()
                while (link.delivered < op.cut.full() && link.step()) Unit
            }
            is Op.Overlap -> if (op.a != op.b && op.b != op.c && op.a != op.c) {
                val ab = SteppedLink(this, replicas[op.a], replicas[op.b])
                val bc = SteppedLink(this, replicas[op.b], replicas[op.c])
                ab.start()
                bc.start()
                var moved = true
                while (moved) {
                    moved = false
                    if (ab.delivered < op.cutAb.full() && ab.step()) moved = true
                    if (bc.delivered < op.cutBc.full() && bc.step()) moved = true
                }
            }
        }
    }

    /** A cut of 12 or more means the sync is not cut. */
    private fun Int.full(): Int = if (this >= 12) Int.MAX_VALUE else this

    /** Property 2: no phone's summary promises a record state the phone does not hold. */
    private fun World.checkPromisesKept() {
        val everywhere = replicas.flatMap { it.records }
        for ((i, r) in replicas.withIndex()) {
            for (record in everywhere) {
                if (record.version.entries.all { r.summary.covers(it) }) {
                    val mine = r[record.id]
                    withClue("phone $i's summary covers ${record.id} as held elsewhere, but its copy lacks some of it") {
                        (mine != null && mine.mergeWith(record) == mine) shouldBe true
                    }
                }
            }
        }
    }

    @OptIn(ExperimentalKotest::class)
    @Test
    fun `skipping records listed in the dots never loses a record and never makes phones disagree`() = runBlocking<Unit> {
        val stats = Stats()
        checkAll(PropTestConfig(iterations = 300), Arb.list(ops, 1..40)) { history ->
            val dotted = World(withDots = true, stats, phones)
            val plain = World(withDots = false, stats, phones)
            val created = mutableSetOf<RecordId>()
            for ((step, op) in history.withIndex()) {
                dotted.apply(op, created)
                plain.apply(op, mutableSetOf())
                for (world in listOf(dotted, plain)) {
                    withClue("after step $step ($op), dots = ${world.withDots}") { world.checkPromisesKept() }
                }
            }
            for (world in listOf(dotted, plain)) {
                repeat(2) {
                    for (a in 0 until phones) for (b in a + 1 until phones) {
                        SteppedLink(world, world.replicas[a], world.replicas[b]).apply { start(); while (step()) Unit }
                    }
                }
                withClue("no record lost (dots = ${world.withDots})") {
                    world.replicas.forEach { r -> r.records.map { it.id }.toSet() shouldBe created }
                }
                withClue("all phones agree (dots = ${world.withDots})") {
                    world.replicas.forEach { r -> r.records.toList() shouldBe world.replicas[0].records.toList() }
                }
            }
        }
        println(
            "  DOTS: ${stats.skipped} records skipped by dots; records sent ${stats.recordsWithDots} with dots, " +
                "${stats.recordsWithoutDots} without",
        )
        assertTrue(stats.skipped > 0, "the histories never made a dot skip anything, so they test nothing")
        assertTrue(stats.recordsWithDots < stats.recordsWithoutDots)
    }
}
