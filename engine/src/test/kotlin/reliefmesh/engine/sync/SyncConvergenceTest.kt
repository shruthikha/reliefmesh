package reliefmesh.engine.sync

import io.kotest.assertions.withClue
import io.kotest.common.ExperimentalKotest
import io.kotest.matchers.shouldBe
import io.kotest.property.Arb
import io.kotest.property.PropTestConfig
import io.kotest.property.arbitrary.bind
import io.kotest.property.arbitrary.choice
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import reliefmesh.engine.clock.FakeClock
import reliefmesh.engine.clock.HybridLogicalClock
import reliefmesh.engine.record.Location
import reliefmesh.engine.record.MissingPerson
import reliefmesh.engine.record.Record
import reliefmesh.engine.record.RecordId
import reliefmesh.engine.record.RescueRequest
import reliefmesh.engine.record.ResourceKind
import reliefmesh.engine.record.ResourcePoint
import reliefmesh.engine.record.personEdits
import reliefmesh.engine.record.rescueEdits
import reliefmesh.engine.record.resourceEdits

/**
 * The big one: random creates, edits and syncs on 3 phones with skewed clocks,
 * where any sync may drop partway. Afterwards every pair syncs fully, and then
 * all phones must hold exactly the same records: nothing lost, nothing extra.
 */
class SyncConvergenceTest {

    private sealed interface Op {
        data class Create(val phone: Int, val kind: Int) : Op
        data class Edit(val phone: Int, val record: Int, val edit: Int) : Op
        data class Sync(val a: Int, val b: Int, val dropAfter: Int) : Op
    }

    private val phone = Arb.int(0..2)
    private val ops: Arb<Op> = Arb.choice(
        Arb.bind(phone, Arb.int(0..2)) { p, k -> Op.Create(p, k) },
        Arb.bind(phone, Arb.int(0..50), Arb.int(0..50)) { p, r, e -> Op.Edit(p, r, e) },
        // dropAfter 0..6: often the link drops early; 6+ usually completes.
        Arb.bind(phone, phone, Arb.int(0..8)) { a, b, d -> Op.Sync(a, b, d) },
    )

    @OptIn(ExperimentalKotest::class) // PropTestConfig(iterations) is marked experimental in Kotest
    @Test
    fun `phones converge after random edits and dropped syncs`() = runBlocking<Unit> {
        checkAll(PropTestConfig(iterations = 500), Arb.list(ops, 0..40)) { history ->
            val clocks = listOf(0L, 3_000L, -5_000L).map { skew -> FakeClock(1_800_000_000_000 + skew) }
            val phones = clocks.mapIndexed { i, c -> Replica(HybridLogicalClock(c, "p$i")) }
            val created = mutableSetOf<RecordId>()

            for (op in history) {
                clocks.forEach { it.advance(7) }
                when (op) {
                    is Op.Create -> created += create(phones[op.phone], op.kind)
                    is Op.Edit -> edit(phones[op.phone], op.record, op.edit)
                    is Op.Sync -> if (op.a != op.b) InMemoryLink(phones[op.a], phones[op.b]).run(op.dropAfter)
                }
            }

            // Everyone meets everyone, connections stay up.
            repeat(2) {
                for (a in phones.indices) for (b in phones.indices) if (a < b) InMemoryLink.sync(phones[a], phones[b])
            }

            withClue("no record lost or invented") {
                phones.forEach { p -> p.records.map { it.id }.toSet() shouldBe created }
            }
            withClue("all phones hold identical records") {
                phones.forEach { p -> p.records.toList() shouldBe phones[0].records.toList() }
            }
        }
    }

    private val here = Location.ofDegrees(14.5995, 120.9842)

    private fun create(on: Replica, kind: Int): RecordId {
        val record: Record = when (kind) {
            0 -> RescueRequest.create(on.clock, here, 2, needs = listOf("water"))
            1 -> MissingPerson.create(on.clock, "Maria", here, 34)
            else -> ResourcePoint.create(on.clock, ResourceKind.WATER, "Gym", here, listOf("water"))
        }
        on.writeLocal(record)
        return record.id
    }

    /** Apply edit number [edit] to record number [index] on this phone, if it has any records. */
    private fun edit(on: Replica, index: Int, edit: Int) {
        if (on.records.isEmpty()) return
        val record = on.records.elementAt(index % on.records.size)
        val edited: Record = when (record) {
            is RescueRequest -> rescueEdits[edit % rescueEdits.size].apply(record, on.clock)
            is MissingPerson -> personEdits[edit % personEdits.size].apply(record, on.clock)
            is ResourcePoint -> resourceEdits[edit % resourceEdits.size].apply(record, on.clock)
        }
        if (edited != record) on.writeLocal(edited)
    }
}
