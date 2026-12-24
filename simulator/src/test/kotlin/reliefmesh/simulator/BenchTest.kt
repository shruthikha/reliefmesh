package reliefmesh.simulator

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import reliefmesh.engine.record.Location
import reliefmesh.engine.record.MissingPerson
import reliefmesh.engine.record.Priority
import reliefmesh.engine.record.RecordCodec
import reliefmesh.engine.sync.RecordVerifier
import java.util.Locale

/** Metrics and benchmark runs (ADR-016). */
class BenchTest {
    private val here = Location.ofDegrees(14.5995, 120.9842)

    /** Small and dense enough that every phone is in one cluster, so the run converges. */
    private val small = Scenario(
        "test", phones = 30, seed = 3, records = 12, meanNeighbours = 25.0,
        editWindowMillis = 5_000, failuresUntilMillis = 20_000, endMillis = 40_000,
    )

    private fun csv(r: RunResult) = listOf(Bench.runsRow(r)) + Bench.spreadRows(r)

    @Test
    fun `the same scenario gives the same CSV, with one thread or four`() {
        val failing = small.copy(linkBreakRate = 0.2, outageChance = 0.01)
        val first = csv(Bench.run(failing))
        assertEquals(first, csv(Bench.run(failing)), "two sequential runs")
        WorkerPool(4).use { assertEquals(first, csv(Bench.run(failing, it)), "sequential vs pool") }
    }

    @Test
    fun `the verification cache does not change the run`() {
        val failing = small.copy(linkBreakRate = 0.2, outageChance = 0.01)
        assertEquals(
            csv(Bench.run(failing, verifier = RecordVerifier.DIRECT)),
            csv(Bench.run(failing, verifier = VerifiedRecordCache())),
        )
    }

    @Test
    fun `the arrival table agrees with what every phone holds`() {
        for (scenario in listOf(small, small.copy(linkBreakRate = 0.2, outageChance = 0.01))) {
            val result = Bench.run(scenario)
            val s = result.summary
            assertEquals(0, s.bookkeepingErrors, "$scenario")
            assertEquals(0, s.duplicated, "$scenario")
            assertEquals(0, s.missingAtEnd, "$scenario")
            assertNotNull(s.convergedMillis, "$scenario")
            assertTrue(s.records > 0 && s.sosRecords > 0, "the scenario should write both kinds")
            // Once converged, every record is on every phone 60 s after it was written.
            assertEquals(100.0, result.metrics.coverageCurve(Priority.NORMAL, listOf(60_000L))!!.single(), 1e-9)
        }
    }

    @Test
    fun `failures are counted when they are on`() {
        val r = Bench.run(small.copy(linkBreakRate = 0.2, outageChance = 0.01))
        assertTrue(r.metrics.linkBreaks > 0, "no link broke")
        assertTrue(r.outages > 0, "no phone went offline")
        assertEquals(0, Bench.run(small).metrics.linkBreaks)
    }

    @Test
    fun `watching a run does not change it`() {
        fun trace(observe: Boolean): List<String> {
            val scheduler = Scheduler()
            val phones = (1..8).map { SimPhone(it, scheduler, Bandwidth.bytesPerSecond(50_000)) }
            phones.forEach { p ->
                repeat(5) { i -> p.replica.writeLocal(MissingPerson.create(p.replica.author, "P${p.number}-$i", here)) }
            }
            val observer = if (observe) MetricsRecorder(scheduler, phones) else LinkObserver.NONE
            val faultRandom = kotlin.random.Random(9)
            Mobility(
                scheduler, phones, Zone(150.0, 150.0), 4, 60.0, Latency.constant(20),
                faults = LinkFaults { faultRandom.nextDouble() < 0.1 }, observer = observer,
            ).start()
            val events = mutableListOf<String>()
            while (scheduler.nowMillis < 60_000 && scheduler.runNext()) events += "${scheduler.nowMillis}:${scheduler.pendingCount}"
            return events + phones.map { p -> p.replica.records.joinToString { RecordCodec.encode(it).contentToString() } }
        }
        assertEquals(trace(observe = false), trace(observe = true))
    }

    @Test
    fun `one sync is counted exactly`() {
        val scheduler = Scheduler()
        val alice = SimPhone(1, scheduler)
        val bob = SimPhone(2, scheduler)
        val metrics = MetricsRecorder(scheduler, listOf(alice, bob))
        repeat(3) { i ->
            val record = MissingPerson.create(alice.replica.author, "Person $i", here)
            alice.replica.writeLocal(record)
            metrics.written(alice, record)
        }
        val bobs = MissingPerson.create(bob.replica.author, "Bob's", here)
        bob.replica.writeLocal(bobs)
        metrics.written(bob, bobs)

        SimLink(scheduler, alice, bob, Latency.constant(10), observer = metrics).start()
        scheduler.runUntil(1_000)

        assertEquals(1, metrics.syncsStarted)
        assertEquals(4, metrics.fullStateRecords, "full-state sync would send both whole stores")
        assertEquals(4, metrics.recordsSent, "delta sync sent each missing record once")
        assertEquals(6, metrics.messagesSent, "Hello, Records, Done in each direction")
        assertEquals(0, metrics.redundantRecords)
        assertTrue(metrics.bytesSent > 0)
        val summary = metrics.summarize()
        assertEquals(20L, summary.convergedMillis, "Hello then Records, 10 ms each way")
        assertEquals(0, summary.bookkeepingErrors)
    }

    @Test
    fun `with sync on change off, a run is exactly the step 2_7 run`() {
        // docs/bench/runs.csv from step 2.7, row "baseline,100,2".
        val r = Bench.run(Scenario("baseline", 100, 2, syncOnChange = false))
        assertEquals(30_052L, r.summary.convergedMillis)
        assertEquals(5_006L, r.metrics.syncsStarted)
        assertEquals(23_448L, r.metrics.messagesSent)
        assertEquals(6_112_323L, r.metrics.bytesSent)
        assertEquals(7_048L, r.summary.sosT90Millis)
    }

    @Test
    fun `CSV numbers use a dot whatever the machine's language`() {
        val saved = Locale.getDefault()
        try {
            Locale.setDefault(Locale.GERMANY) // writes 1,5 for one and a half
            val row = Bench.runsRow(Bench.run(small))
            assertEquals(Bench.RUNS_HEADER.split(",").size, row.split(",").size, row)
        } finally {
            Locale.setDefault(saved)
        }
    }
}
