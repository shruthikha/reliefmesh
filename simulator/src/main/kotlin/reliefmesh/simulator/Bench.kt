package reliefmesh.simulator

import reliefmesh.engine.record.Location
import reliefmesh.engine.record.MissingPerson
import reliefmesh.engine.record.PersonStatus
import reliefmesh.engine.record.Priority
import reliefmesh.engine.record.Record
import reliefmesh.engine.record.RescueRequest
import reliefmesh.engine.record.RescueStatus
import reliefmesh.engine.sync.RecordVerifier
import reliefmesh.engine.sync.Workers
import java.io.File
import java.io.Writer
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
 *
 * On top of the mixed records, a scenario can write [edits] to records that
 * already exist and [matchedPairs] of an SOS and a normal record written by one
 * phone at one moment (ADR-020). Each kind of write draws from its own seeded
 * random numbers, so adding edits or pairs leaves the mixed records, their
 * writers and their times exactly as they were.
 */
data class Scenario(
    val name: String,
    val phones: Int,
    val seed: Long,
    /** Mixed records, written by random phones at random times during [editWindowMillis]. */
    val records: Int = phones / 4,
    /** Share of mixed records that are SOS (rescue requests); the rest are missing persons. */
    val sosShare: Double = 0.2,
    val editWindowMillis: Long = 20_000,
    /** Edits to existing records, by a random phone that holds the record, during [editWindowMillis]. */
    val edits: Int = 0,
    /** Pairs of an SOS and a normal record written by one phone at one moment, during [editWindowMillis]. */
    val matchedPairs: Int = 0,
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
    /** Fallback resync for unpromised records (ADR-015). A knob for diagnosis. */
    val resyncMillis: Long = 10_000,
    /** Pass news on at once (ADR-019). Off reproduces the step 2.7 protocol, for before/after runs. */
    val syncOnChange: Boolean = true,
    /** Hello deltas within a contact (ADR-022). Off, with sync on change off, reproduces step 2.7. */
    val helloDeltas: Boolean = true,
) {
    /** Side of the square zone, in metres, for the chosen density. */
    val zoneSideMeters: Double get() = sqrt(phones * PI * radioRangeMeters * radioRangeMeters / meanNeighbours)

    /** The protocol, as the CSV names it. */
    val protocol: String get() = if (syncOnChange) "change" else "tick"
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
     * speed; it does not change the result (ADR-018). A [ContactOracle] watches
     * every run for the contact limit; it only reads, so it changes nothing.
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

        // Mixed records: seeded times, writers and kinds, scheduled before the run starts.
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

        // Edits: which record and which phone are picked when the edit happens,
        // among records written by then and phones that hold them.
        val editRandom = Random(scenario.seed * 17 + 3)
        repeat(scenario.edits) {
            val at = editRandom.nextLong(0, scenario.editWindowMillis)
            val pick = Random(editRandom.nextLong())
            scheduler.at(at) { edit(phones, metrics, pick) }
        }

        // Matched pairs: one phone writes a normal record, then an SOS, in one event.
        // Normal first, so the SOS gets no head start from the order of writing.
        val pairRandom = Random(scenario.seed * 19 + 11)
        repeat(scenario.matchedPairs) { k ->
            val at = pairRandom.nextLong(0, scenario.editWindowMillis)
            val writer = phones[pairRandom.nextInt(phones.size)]
            scheduler.at(at) {
                val author = writer.replica.author
                val normal = MissingPerson.create(author, "Pair $k", here)
                writer.writeLocal(normal)
                metrics.written(writer, normal, pair = k)
                val sos = RescueRequest.create(author, here, 1, needs = listOf("pair $k"))
                writer.writeLocal(sos)
                metrics.written(writer, sos, pair = k)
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
            resyncMillis = scenario.resyncMillis, syncOnChange = scenario.syncOnChange, helloDeltas = scenario.helloDeltas,
            observer = metrics, movement = MovementModel.RANDOM_WAYPOINT,
        )
        val oracle = ContactOracle(scheduler, phones, scenario.radioRangeMeters).also { it.start(scenario.endMillis) }
        watch(scheduler, phones)
        mobility.start()
        scheduler.at(scenario.failuresUntilMillis) {
            failuresOn = false
            mobility.stopOutages()
        }
        scheduler.runUntil(scenario.endMillis)

        return RunResult(
            scenario, phones, metrics.summarize(oracle), metrics, mobility.outagesStarted,
            (System.nanoTime() - started) / 1_000_000,
        )
    }

    /** One edit: a random record written so far, edited by a random phone that holds it. */
    private fun edit(phones: List<SimPhone>, metrics: MetricsRecorder, pick: Random) {
        val created = metrics.writes.filter { it.kind == MetricsRecorder.Kind.CREATE }
        if (created.isEmpty()) return
        val target = created[pick.nextInt(created.size)].id
        val holders = phones.filter { it.replica[target] != null }
        val editor = holders[pick.nextInt(holders.size)]
        val by = editor.replica.author
        val edited: Record = when (val current = editor.replica[target]) {
            is RescueRequest -> current.withStatus(if (pick.nextBoolean()) RescueStatus.IN_PROGRESS else RescueStatus.RESOLVED, by)
            is MissingPerson -> current.withStatus(if (pick.nextBoolean()) PersonStatus.FOUND_SAFE else PersonStatus.FOUND_INJURED, by)
            else -> return
        }
        editor.writeLocal(edited)
        metrics.written(editor, edited, MetricsRecorder.Kind.EDIT)
    }

    /**
     * The full benchmark: several hours on 8 threads (ADR-016, ADR-020).
     * [quick] is a small version for checks.
     *
     * - baseline and failures: exactly the step 2.7 scenarios and seeds, so the
     *   before/after chart compares like with like (2.7 ran them with the tick protocol).
     * - workload: edits and matched SOS pairs at 500 phones, with both protocols.
     */
    fun suite(quick: Boolean): List<Scenario> {
        if (quick) {
            return listOf(50, 100).flatMap { n -> (1L..2L).map { Scenario("baseline", n, it) } } +
                listOf(0.0, 0.2).flatMap { rate -> (1L..2L).map { failures(50, rate, it) } } +
                listOf(false, true).flatMap { on -> (1L..2L).map { workload(100, it, on) } }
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
        val workload = listOf(false, true).flatMap { on -> (1L..10L).map { workload(500, it, on) } }
        return baseline + failures + workload
    }

    private fun failures(phones: Int, linkBreakRate: Double, seed: Long) = Scenario(
        "failures", phones, seed,
        linkBreakRate = linkBreakRate,
        outageChance = if (linkBreakRate > 0) 0.002 else 0.0,
    )

    /** Edits to half as many records as there are, and one matched pair per 20 phones. */
    private fun workload(phones: Int, seed: Long, syncOnChange: Boolean) = Scenario(
        "workload", phones, seed,
        edits = phones / 8, matchedPairs = phones / 20, syncOnChange = syncOnChange,
    )

    /**
     * Runs [scenarios] and writes runs.csv, spread.csv and cost.csv to [out].
     * Each run's rows are written and flushed as soon as it finishes, so a run
     * that is stopped part way keeps every finished row.
     */
    fun runSuite(scenarios: List<Scenario>, workers: Workers, threads: Int, out: File, afterRun: (Int, RunResult) -> Unit = { _, _ -> }) {
        out.mkdirs()
        File(out, "runs.csv").bufferedWriter().use { runs ->
            File(out, "spread.csv").bufferedWriter().use { spread ->
                File(out, "cost.csv").bufferedWriter().use { cost ->
                    runs.line(RUNS_HEADER)
                    spread.line(SPREAD_HEADER)
                    cost.line(COST_HEADER)
                    scenarios.forEachIndexed { i, scenario ->
                        val result = run(scenario, workers)
                        runs.line(runsRow(result))
                        spreadRows(result).forEach { spread.write(it + "\n") }
                        spread.flush()
                        cost.line(costRow(result, threads))
                        afterRun(i, result)
                    }
                }
            }
        }
    }

    private fun Writer.line(text: String) {
        write(text + "\n")
        flush()
    }

    // ---- CSV ----------------------------------------------------------------
    // Locale.ROOT everywhere: a comma as decimal point would break the files.

    private fun seconds(millis: Long?): String = millis?.let { String.format(Locale.ROOT, "%.3f", it / 1000.0) } ?: ""

    private fun number(value: Double): String = String.format(Locale.ROOT, "%.4f", value)

    private fun percent(part: Long, whole: Long): String = if (whole == 0L) "" else number(100.0 * part / whole)

    /** The step 2.7 columns in their old order, then the step 2.8 ones (ADR-020, ADR-021). */
    const val RUNS_HEADER =
        "scenario,phones,seed,link_break_rate,outage_chance,records,sos_records," +
            "link_breaks,outages,failures,last_edit_s,converged_s,convergence_after_last_edit_s," +
            "missing_at_end,duplicated,bookkeeping_errors,syncs,messages_sent,bytes_sent," +
            "records_sent,records_full_state,redundant_records,sos_t90_s,normal_t90_s," +
            "protocol,edits,matched_pairs,contact_limit_s,overhead_s,delivery_overhead_p50_s,delivery_overhead_p95_s," +
            "pair_deliveries,sos_first_pct,tie_pct,normal_first_pct,sos_lead_p50_s,control_bytes"

    fun runsRow(r: RunResult): String {
        val s = r.scenario
        val m = r.summary
        val x = r.metrics
        val p = m.pairs
        return listOf(
            s.name, s.phones, s.seed, number(s.linkBreakRate), number(s.outageChance), m.records, m.sosRecords,
            x.linkBreaks, r.outages, x.linkBreaks + r.outages,
            seconds(m.lastEditMillis), seconds(m.convergedMillis), seconds(m.convergenceAfterLastEditMillis),
            m.missingAtEnd, m.duplicated, m.bookkeepingErrors, x.syncsStarted, x.messagesSent, x.bytesSent,
            x.recordsSent, x.fullStateRecords, x.redundantRecords, seconds(m.sosT90Millis), seconds(m.normalT90Millis),
            s.protocol, m.edits, p.pairs, seconds(m.contactLimitAfterLastEditMillis), seconds(m.overheadMillis),
            seconds(m.overheadP50Millis), seconds(m.overheadP95Millis),
            if (p.pairs == 0) "" else p.deliveries,
            percent(p.sosFirst, p.deliveries), percent(p.ties, p.deliveries), percent(p.normalFirst, p.deliveries),
            seconds(p.sosLeadP50Millis), x.controlBytesSent,
        ).joinToString(",")
    }

    const val SPREAD_HEADER = "scenario,phones,seed,protocol,priority,t_s,coverage_pct"

    fun spreadRows(r: RunResult): List<String> {
        val s = r.scenario
        return listOf(Priority.SOS, Priority.NORMAL).flatMap { priority ->
            val curve = r.metrics.coverageCurve(priority, spreadGridMillis) ?: return@flatMap emptyList()
            spreadGridMillis.zip(curve) { t, pct ->
                "${s.name},${s.phones},${s.seed},${s.protocol},${priority.name.lowercase()},${seconds(t)},${number(pct)}"
            }
        }
    }

    const val COST_HEADER = "scenario,phones,seed,protocol,threads,wall_s"

    fun costRow(r: RunResult, threads: Int): String =
        "${r.scenario.name},${r.scenario.phones},${r.scenario.seed},${r.scenario.protocol},$threads,${seconds(r.wallMillis)}"
}
