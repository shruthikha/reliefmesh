package reliefmesh.simulator

import reliefmesh.engine.record.Location
import reliefmesh.engine.record.MissingPerson
import reliefmesh.engine.record.Priority
import reliefmesh.engine.record.RescueRequest
import reliefmesh.engine.sync.RecordVerifier
import reliefmesh.engine.sync.Workers
import java.util.Locale
import kotlin.math.PI
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * One benchmark run: phones walking in a zone, records written at seeded times,
 * optional link breaks and outages, then a quiet period to settle (ADR-016).
 * Phones move by random waypoint (ADR-017).
 *
 * The zone grows with the number of phones so that density stays the same: on
 * average each phone has [meanNeighbours] others within radio range. Without
 * that, adding phones would also make the mesh denser, and the scale chart
 * would show density, not size.
 */
data class Scenario(
    val name: String,
    val phones: Int,
    val seed: Long,
    /** Records written in all, by random phones at random times during [editWindowMillis]. */
    val records: Int = phones / 4,
    /** Share of records that are SOS (rescue requests); the rest are missing persons. */
    val sosShare: Double = 0.2,
    val editWindowMillis: Long = 20_000,
    /** Chance that a link breaks before each message, while failures are on. */
    val linkBreakRate: Double = 0.0,
    /** Chance per second that an online phone switches off, while failures are on. */
    val outageChance: Double = 0.0,
    /** Failures stop here, so the run can settle. */
    val failuresUntilMillis: Long = 80_000,
    /** Long enough after the last edit for phones that start far from the rest to walk into range. */
    val endMillis: Long = 320_000,
    val radioRangeMeters: Double = 50.0,
    val meanNeighbours: Double = 6.0,
    val bytesPerSecond: Long = 100_000,
    val latencyMillis: Long = 20,
    /** Fallback resync for unpromised records (ADR-015). DIAGNOSTIC knob for step 2.8. */
    val resyncMillis: Long = 10_000,
    /** Pass news on at once (ADR-019). Off reproduces the step 2.7 protocol, for before/after runs. */
    val syncOnChange: Boolean = true,
) {
    /** Side of the square zone, in metres, for the chosen density. */
    val zoneSideMeters: Double get() = sqrt(phones * PI * radioRangeMeters * radioRangeMeters / meanNeighbours)
}

/** One finished run: what happened, the spread curves, and what it cost on the wall clock. */
class RunResult(
    val scenario: Scenario,
    /** The phones as they were at the end, for checks against their stores. */
    val phones: List<SimPhone>,
    val summary: RunSummary,
    val metrics: MetricsRecorder,
    val outages: Int,
    val wallMillis: Long,
)

object Bench {
    private val here = Location.ofDegrees(14.5995, 120.9842)

    /** Points of the spread curve: 0 to 60 s after a record is written, every 0.5 s. */
    val spreadGridMillis: List<Long> = (0..120).map { it * 500L }

    /**
     * Runs [scenario]. [verifier] defaults to a fresh [VerifiedRecordCache] for
     * speed; it does not change the result (ADR-018).
     */
    fun run(
        scenario: Scenario,
        workers: Workers = Workers.SEQUENTIAL,
        verifier: RecordVerifier = VerifiedRecordCache(),
        /** Called once before the run starts, to attach passive probes (diagnostics). */
        watch: (Scheduler, List<SimPhone>) -> Unit = { _, _ -> },
    ): RunResult {
        val started = System.nanoTime()
        val scheduler = Scheduler()
        val bandwidth = Bandwidth.bytesPerSecond(scenario.bytesPerSecond)
        val phones = (1..scenario.phones).map { SimPhone(it, scheduler, bandwidth, workers, verifier) }
        val metrics = MetricsRecorder(scheduler, phones)

        // Writes: seeded times, writers and kinds, scheduled before the run starts.
        val writeRandom = Random(scenario.seed * 31 + 7)
        repeat(scenario.records) { k ->
            val at = writeRandom.nextLong(0, scenario.editWindowMillis)
            val writer = phones[writeRandom.nextInt(phones.size)]
            val sos = writeRandom.nextDouble() < scenario.sosShare
            scheduler.at(at) {
                val author = writer.replica.author
                val record = if (sos) {
                    RescueRequest.create(author, here, 2, needs = listOf("water"))
                } else {
                    MissingPerson.create(author, "Person $k", here)
                }
                writer.writeLocal(record)
                metrics.written(writer, record)
            }
        }

        var failuresOn = true
        val faultRandom = Random(scenario.seed * 13 + 5)
        val faults = if (scenario.linkBreakRate > 0) {
            LinkFaults { failuresOn && faultRandom.nextDouble() < scenario.linkBreakRate }
        } else {
            LinkFaults.NONE
        }
        val mobility = Mobility(
            scheduler, phones, Zone(scenario.zoneSideMeters, scenario.zoneSideMeters), scenario.seed,
            scenario.radioRangeMeters, Latency.constant(scenario.latencyMillis),
            faults = faults, outageChancePerStep = scenario.outageChance, outageSteps = 5..30,
            resyncMillis = scenario.resyncMillis, syncOnChange = scenario.syncOnChange,
            observer = metrics, movement = MovementModel.RANDOM_WAYPOINT,
        )
        watch(scheduler, phones)
        mobility.start()
        scheduler.at(scenario.failuresUntilMillis) {
            failuresOn = false
            mobility.stopOutages()
        }
        scheduler.runUntil(scenario.endMillis)

        return RunResult(scenario, phones, metrics.summarize(), metrics, mobility.outagesStarted, (System.nanoTime() - started) / 1_000_000)
    }

    /** The full benchmark: over an hour on 8 threads (ADR-016). [quick] is a small version for checks. */
    fun suite(quick: Boolean): List<Scenario> {
        if (quick) {
            return listOf(50, 100).flatMap { n -> (1L..2L).map { Scenario("baseline", n, it) } } +
                listOf(0.0, 0.2).flatMap { rate -> (1L..2L).map { failures(50, rate, it) } }
        }
        // 500 phones gets 10 seeds for the spread chart; 1,000 phones costs most, so 3.
        val baseline = listOf(100, 250, 500, 1000).flatMap { n ->
            val seeds = when (n) {
                500 -> 1L..10L
                1000 -> 1L..3L
                else -> 1L..5L
            }
            seeds.map { Scenario("baseline", n, it) }
        }
        // A break rate of 0 would repeat the 250-phone baseline runs exactly, so it is left out.
        val failures = listOf(0.1, 0.2, 0.3).flatMap { rate -> (1L..5L).map { failures(250, rate, it) } }
        return baseline + failures
    }

    private fun failures(phones: Int, linkBreakRate: Double, seed: Long) = Scenario(
        "failures", phones, seed,
        linkBreakRate = linkBreakRate,
        outageChance = if (linkBreakRate > 0) 0.002 else 0.0,
    )

    // ---- CSV ----------------------------------------------------------------
    // Locale.ROOT everywhere: a comma as decimal point would break the files.

    private fun seconds(millis: Long?): String = millis?.let { String.format(Locale.ROOT, "%.3f", it / 1000.0) } ?: ""

    private fun number(value: Double): String = String.format(Locale.ROOT, "%.4f", value)

    const val RUNS_HEADER =
        "scenario,phones,seed,link_break_rate,outage_chance,records,sos_records," +
            "link_breaks,outages,failures,last_edit_s,converged_s,convergence_after_last_edit_s," +
            "missing_at_end,duplicated,bookkeeping_errors,syncs,messages_sent,bytes_sent," +
            "records_sent,records_full_state,redundant_records,sos_t90_s,normal_t90_s"

    fun runsRow(r: RunResult): String {
        val s = r.scenario
        val m = r.summary
        val x = r.metrics
        return listOf(
            s.name, s.phones, s.seed, number(s.linkBreakRate), number(s.outageChance), m.records, m.sosRecords,
            x.linkBreaks, r.outages, x.linkBreaks + r.outages,
            seconds(m.lastEditMillis), seconds(m.convergedMillis), seconds(m.convergenceAfterLastEditMillis),
            m.missingAtEnd, m.duplicated, m.bookkeepingErrors, x.syncsStarted, x.messagesSent, x.bytesSent,
            x.recordsSent, x.fullStateRecords, x.redundantRecords, seconds(m.sosT90Millis), seconds(m.normalT90Millis),
        ).joinToString(",")
    }

    const val SPREAD_HEADER = "scenario,phones,seed,priority,t_s,coverage_pct"

    fun spreadRows(r: RunResult): List<String> {
        val s = r.scenario
        return listOf(Priority.SOS, Priority.NORMAL).flatMap { priority ->
            val curve = r.metrics.coverageCurve(priority, spreadGridMillis) ?: return@flatMap emptyList()
            spreadGridMillis.zip(curve) { t, pct ->
                "${s.name},${s.phones},${s.seed},${priority.name.lowercase()},${seconds(t)},${number(pct)}"
            }
        }
    }

    const val COST_HEADER = "scenario,phones,seed,threads,wall_s"

    fun costRow(r: RunResult, threads: Int): String =
        "${r.scenario.name},${r.scenario.phones},${r.scenario.seed},$threads,${seconds(r.wallMillis)}"
}
