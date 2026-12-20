package reliefmesh.engine.sync

import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import io.kotest.property.Arb
import io.kotest.property.PropTestConfig
import io.kotest.property.arbitrary.bind
import io.kotest.property.arbitrary.choice
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.map
import io.kotest.property.checkAll
import io.kotest.common.ExperimentalKotest
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import reliefmesh.engine.clock.FakeClock
import reliefmesh.engine.record.Location
import reliefmesh.engine.record.RecordId
import reliefmesh.engine.record.RescueRequest
import reliefmesh.engine.record.rescueEdits
import reliefmesh.engine.testAuthor

/**
 * PHASE 1 GATE (CLAUDE.md): "random edits on 3 replicas always converge".
 *
 * Three phones make random signed edits to random SOS records and sync in
 * random pairs. Afterwards every pair syncs once more, and all three phones
 * must hold the same records, every one of them signature-valid, with none
 * lost. Passing this test is what completes Phase 1.
 */
class Phase1GateTest {

    private sealed interface Op {
        data class Create(val phone: Int) : Op
        data class Edit(val phone: Int, val record: Int, val edit: Int) : Op
        data class Sync(val a: Int, val b: Int) : Op
    }

    private val phone = Arb.int(0..2)
    private val ops: Arb<Op> = Arb.choice(
        phone.map { p -> Op.Create(p) },
        Arb.bind(phone, Arb.int(0..50), Arb.int(0..50)) { p, r, e -> Op.Edit(p, r, e) },
        Arb.bind(phone, phone) { a, b -> Op.Sync(a, b) },
    )

    @OptIn(ExperimentalKotest::class)
    @Test
    fun `PHASE 1 GATE - random edits on 3 replicas always converge`() = runBlocking<Unit> {
        var totalRecords = 0
        var totalSyncs = 0

        checkAll(PropTestConfig(iterations = 200), Arb.list(ops, 1..30)) { history ->
            val clock = FakeClock(1_800_000_000_000)
            val replicas = (1..3).map { Replica(testAuthor(it.toLong(), clock)) }
            val created = mutableSetOf<RecordId>()

            for (op in history) {
                clock.advance(5)
                when (op) {
                    is Op.Create -> {
                        val sos = RescueRequest.create(replicas[op.phone].author, Location.ofDegrees(14.6, 121.0), 2)
                        replicas[op.phone].writeLocal(sos)
                        created += sos.id
                    }
                    is Op.Edit -> {
                        val p = replicas[op.phone]
                        if (p.records.isNotEmpty()) {
                            val target = p.records.elementAt(op.record % p.records.size) as RescueRequest
                            val edited = rescueEdits[op.edit % rescueEdits.size].apply(target, p.author)
                            // An edit that changes nothing (e.g. removing an absent need) is not an edit.
                            if (edited != target) p.writeLocal(edited)
                        }
                    }
                    is Op.Sync -> if (op.a != op.b) {
                        InMemoryLink.sync(replicas[op.a], replicas[op.b])
                        totalSyncs++
                    }
                }
            }

            // Final round: every pair syncs fully, twice, so news can travel around.
            repeat(2) {
                for (a in replicas.indices) for (b in replicas.indices) if (a < b) {
                    InMemoryLink.sync(replicas[a], replicas[b])
                    totalSyncs++
                }
            }

            totalRecords += created.size
            withClue("no record lost") {
                replicas.forEach { r -> r.records.map { it.id }.toSet() shouldBe created }
            }
            withClue("all replicas identical") {
                replicas.forEach { r -> r.records.toList() shouldBe replicas[0].records.toList() }
            }
            withClue("every record still carries valid signatures") {
                replicas.forEach { r -> r.records.forEach { it.verify(r.keys) shouldBe true } }
            }
        }

        println("  GATE: 200 random 3-replica histories converged; $totalRecords records created, $totalSyncs syncs run")
    }
}
