package reliefmesh.engine.sync

import io.kotest.assertions.withClue
import io.kotest.common.ExperimentalKotest
import io.kotest.matchers.shouldBe
import io.kotest.property.Arb
import io.kotest.property.PropTestConfig
import io.kotest.property.arbitrary.bind
import io.kotest.property.arbitrary.boolean
import io.kotest.property.arbitrary.choice
import io.kotest.property.arbitrary.enum
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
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
 * Hello deltas end to end (ADR-022): phones keep a [Contact] per pair across
 * several syncs, so later Hellos are deltas. Random histories cut syncs after
 * any message (the contact stays open, as when a sync is abandoned), drop a
 * Hello, swap a Hello with the message behind it, deliver a cut sync's
 * leftover Hellos late into the next sync on the contact, break links (the
 * contact ends), and run two syncs through one phone at once. A protocol
 * error ends the contact, as a link owner would.
 *
 * Faults touch Hellos (and NeedFullHello) only. Dropping or reordering
 * Records or Done breaks ADR-007 itself, with or without deltas: a phone that
 * gets Done after a lost Records message promises records it never got. This
 * test found exactly that when its faults hit any message; the same history
 * failed with deltas switched off. The protocol relies on the Transport
 * contract: one sync's messages arrive in order, without gaps, or not at all.
 *
 * Checked:
 * 1. After every step, every summary is a kept promise: a phone whose summary
 *    covers every edit in a record held anywhere holds all of that record.
 * 2. Every Hello a session applies, full or rebuilt from a delta, is exactly
 *    the sender's summary and dots at the start of that sync: a delta gives
 *    the same result as a full Hello.
 * 3. After final syncs, nothing is lost and all phones agree.
 * And deltas and the full-Hello fallback must both really happen.
 */
class HelloDeltaSyncPropertyTest {

    private enum class Fault { NONE, NONE_AGAIN, DROP_HELLO, SWAP_HELLO }

    private sealed interface Op {
        data class Create(val phone: Int, val sos: Boolean) : Op
        data class Edit(val phone: Int, val record: Int, val edit: Int) : Op

        /**
         * A sync on the a-b contact (opened if there is none), cut after [cut]
         * deliveries (12 or more: not cut), with [fault] at the first Hello due
         * from delivery [at] on. If [late], Hellos a cut leaves on the way
         * arrive first in the next sync on the contact.
         */
        data class Sync(val a: Int, val b: Int, val cut: Int, val fault: Fault, val at: Int, val late: Boolean) : Op

        /** Syncs a-b and b-c at the same time, one message from each in turn. */
        data class Overlap(val a: Int, val b: Int, val c: Int, val cutAb: Int, val cutBc: Int) : Op

        /** The a-b link breaks: the contact ends, and the next sync opens a new one. */
        data class Break(val a: Int, val b: Int) : Op
    }

    private val phones = 4
    private val phone = Arb.int(0 until phones)
    private val cut = Arb.int(0..16)
    private val ops: Arb<Op> = Arb.choice(
        Arb.bind(phone, Arb.boolean()) { p, sos -> Op.Create(p, sos) },
        Arb.bind(phone, Arb.int(0..50), Arb.int(0..50)) { p, r, e -> Op.Edit(p, r, e) },
        Arb.bind(phone, phone, cut, Arb.enum<Fault>(), Arb.int(0..8), Arb.boolean()) { a, b, k, f, at, late -> Op.Sync(a, b, k, f, at, late) },
        Arb.bind(phone, phone, cut, Arb.enum<Fault>(), Arb.int(0..8), Arb.boolean()) { a, b, k, f, at, late -> Op.Sync(a, b, k, f, at, late) },
        Arb.bind(phone, phone, phone, cut, cut) { a, b, c, k1, k2 -> Op.Overlap(a, b, c, k1, k2) },
        Arb.bind(phone, phone) { a, b -> Op.Break(a, b) },
    )

    private class Stats {
        var deltasApplied = 0L
        var fullHellosAsked = 0L
        var contactsEndedByErrors = 0L
        var hellos = 0L
        var hellosFaulted = 0L
        var lateHellos = 0L
    }

    /** One contact between two phones: a [Contact] for each, and a number that tells contacts apart. */
    private class Pairing(val generation: Int, val i: Int, val j: Int) {
        val contacts = mapOf(i to Contact(), j to Contact())

        /** Hellos a cut sync left on the way, to arrive first in the next sync: to phone i, to phone j. */
        var lateToI = listOf<ByteArray>()
        var lateToJ = listOf<ByteArray>()
    }

    private class World(val stats: Stats, phones: Int) {
        val clock = FakeClock(1_800_000_000_000)
        val replicas = (1..phones).map { Replica(testAuthor(it.toLong(), clock)) }
        val pairings = HashMap<Pair<Int, Int>, Pairing>()
        var generations = 0

        /** (contact, sender, seq) -> the sender's summary and dots when it made that Hello. */
        val meant = HashMap<Triple<Int, Int, Int>, HelloState>()

        fun pairing(a: Int, b: Int): Pairing = pairings.getOrPut(minOf(a, b) to maxOf(a, b)) { Pairing(++generations, minOf(a, b), maxOf(a, b)) }

        fun end(a: Int, b: Int) {
            pairings.remove(minOf(a, b) to maxOf(a, b))
        }
    }

    /** One sync on a contact, delivering one message per [step]. */
    private class SteppedSync(private val world: World, private val pairing: Pairing, private val fault: Fault = Fault.NONE, private val faultAt: Int = 0) {
        private val i = pairing.i
        private val j = pairing.j
        private val toI = ArrayDeque<ByteArray>()
        private val toJ = ArrayDeque<ByteArray>()
        private val sessionI = SyncSession(world.replicas[i], contact = pairing.contacts.getValue(i)) { bytes, _ -> toJ.addLast(sent(bytes, i)) }
        private val sessionJ = SyncSession(world.replicas[j], contact = pairing.contacts.getValue(j)) { bytes, _ -> toI.addLast(sent(bytes, j)) }
        private var nextToJ = true
        private var faultDone = false
        var delivered = 0
            private set
        var broken = false
            private set

        /** Notes what each Hello's sender meant: its state when the sync started (a resend repeats it). */
        private fun sent(bytes: ByteArray, from: Int): ByteArray {
            when (val message = SyncMessageCodec.decode(bytes)) {
                is SyncMessage.Hello -> {
                    world.stats.hellos++
                    val key = Triple(pairing.generation, from, message.seq)
                    if (key !in world.meant) {
                        val r = world.replicas[from]
                        world.meant[key] = HelloState(message.seq, r.summary, r.dots())
                    }
                }
                SyncMessage.NeedFullHello -> world.stats.fullHellosAsked++
                else -> Unit
            }
            return bytes
        }

        fun start() {
            sessionI.start()
            sessionJ.start()
            // Late Hellos from the last sync on this contact overtake this sync's messages.
            for (bytes in pairing.lateToI.reversed()) toI.addFirst(bytes)
            for (bytes in pairing.lateToJ.reversed()) toJ.addFirst(bytes)
            world.stats.lateHellos += pairing.lateToI.size + pairing.lateToJ.size
            pairing.lateToI = emptyList()
            pairing.lateToJ = emptyList()
        }

        /** After a cut: the Hellos still on the way will arrive in the next sync on this contact. */
        fun leaveHellosLate() {
            if (broken) return
            pairing.lateToI = toI.filter { it.isHelloLike() }
            pairing.lateToJ = toJ.filter { it.isHelloLike() }
        }

        private fun ByteArray.isHelloLike(): Boolean = SyncMessageCodec.decode(this).let { it is SyncMessage.Hello || it == SyncMessage.NeedFullHello }

        fun step(): Boolean {
            if (broken) return false
            val toJNext = nextToJ && toJ.isNotEmpty() || toI.isEmpty()
            val queue = if (toJNext) toJ else toI
            if (queue.isEmpty()) return false
            if (!faultDone && delivered >= faultAt && (fault == Fault.DROP_HELLO || fault == Fault.SWAP_HELLO) && queue.first().isHelloLike()) {
                faultDone = true
                world.stats.hellosFaulted++
                if (fault == Fault.DROP_HELLO) queue.removeFirst() else if (queue.size >= 2) queue.add(1, queue.removeFirst())
                if (queue.isEmpty()) return toI.isNotEmpty() || toJ.isNotEmpty()
            }
            val bytes = queue.removeFirst()
            nextToJ = !toJNext
            val (session, receiver, sender) = if (toJNext) Triple(sessionJ, j, i) else Triple(sessionI, i, j)
            val before = session.peerHello
            try {
                session.onMessage(bytes)
            } catch (e: SyncProtocolException) {
                // Out-of-order or missing messages: the link owner drops the link, and the contact ends.
                broken = true
                world.stats.contactsEndedByErrors++
                world.end(i, j)
                return false
            }
            delivered++
            val after = session.peerHello
            if (after != null && after !== before) {
                withClue("phone $receiver applied Hello ${after.seq} from phone $sender: the same as a full Hello") {
                    after shouldBe world.meant.getValue(Triple(pairing.generation, sender, after.seq))
                }
                val message = SyncMessageCodec.decode(bytes)
                if (message is SyncMessage.Hello && message.base != 0) world.stats.deltasApplied++
            }
            return true
        }
    }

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
                val sync = SteppedSync(this, pairing(op.a, op.b), op.fault, op.at)
                sync.start()
                while (sync.delivered < op.cut.full() && sync.step()) Unit
                if (op.late) sync.leaveHellosLate()
            }
            is Op.Overlap -> if (op.a != op.b && op.b != op.c && op.a != op.c) {
                val ab = SteppedSync(this, pairing(op.a, op.b))
                val bc = SteppedSync(this, pairing(op.b, op.c))
                ab.start()
                bc.start()
                var moved = true
                while (moved) {
                    moved = false
                    if (ab.delivered < op.cutAb.full() && ab.step()) moved = true
                    if (bc.delivered < op.cutBc.full() && bc.step()) moved = true
                }
            }
            is Op.Break -> end(op.a, op.b)
        }
    }

    private fun Int.full(): Int = if (this >= 12) Int.MAX_VALUE else this

    /** Property 1: no phone's summary promises a record state the phone does not hold. */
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
    fun `with Hello deltas, phones never lose a record and every delta equals the full Hello`() = runBlocking<Unit> {
        val stats = Stats()
        checkAll(PropTestConfig(iterations = 300), Arb.list(ops, 1..40)) { history ->
            val world = World(stats, phones)
            val created = mutableSetOf<RecordId>()
            for ((step, op) in history.withIndex()) {
                world.apply(op, created)
                withClue("after step $step ($op)") { world.checkPromisesKept() }
            }
            // Two clean rounds on the contacts as they are (deltas and fallbacks included).
            repeat(2) {
                for (a in 0 until phones) for (b in a + 1 until phones) {
                    SteppedSync(world, world.pairing(a, b)).apply { start(); while (step()) Unit }
                }
            }
            withClue("promises after the final rounds") { world.checkPromisesKept() }
            withClue("no record lost") {
                world.replicas.forEach { r -> r.records.map { it.id }.toSet() shouldBe created }
            }
            withClue("all phones agree") {
                world.replicas.forEach { r -> r.records.toList() shouldBe world.replicas[0].records.toList() }
            }
        }
        println(
            "  DELTAS: ${stats.hellos} Hellos, ${stats.deltasApplied} deltas applied, " +
                "${stats.fullHellosAsked} full Hellos asked for, ${stats.hellosFaulted} dropped or swapped, ${stats.lateHellos} late, " +
                "${stats.contactsEndedByErrors} contacts ended by protocol errors",
        )
        assertTrue(stats.deltasApplied > 0, "no delta was applied, so the test proves nothing")
        assertTrue(stats.fullHellosAsked > 0, "no full Hello was asked for, so the fallback was never tested")
    }
}
