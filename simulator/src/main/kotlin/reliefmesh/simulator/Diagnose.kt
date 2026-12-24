package reliefmesh.simulator

import reliefmesh.engine.record.Priority
import reliefmesh.engine.sync.Workers
import java.io.File
import java.util.Locale
import kotlin.math.ceil

/**
 * A diagnostic tool (step 2.8): one run, taken apart against three references
 * from [ContactOracle]: the contact limit, an ideal push protocol, and a
 * protocol paced at one hop per mobility step.
 */
private class Diagnosis(val result: RunResult, val oracle: ContactOracle, hopMillis: Long) {
    val writes = result.metrics.writes
    val lastEdit = writes.maxOf { it.atMillis }
    val instant = writes.map { oracle.contactLimit(it.writer, it.atMillis) }
    val ideal = writes.map { oracle.idealArrivals(it.writer, it.atMillis, hopMillis) }
    val paced = writes.map { oracle.tickPacedArrivals(it.writer, it.atMillis) }
    val actual = writes.map { it.arrivals }

    /** Convergence after the last edit under [table]; null if some phone never gets some record. */
    fun converged(table: List<LongArray>): Long? =
        if (table.any { row -> row.any { it < 0 } }) null else table.maxOf { it.max() } - lastEdit

    /** (record, phone) pairs, writer excluded, as (record index, phone index). */
    val pairs = writes.indices.flatMap { r -> actual[r].indices.filter { it != writes[r].writer }.map { r to it } }

    /** Pairs that arrived earlier than [table] says they could. */
    fun earlier(table: List<LongArray>) = pairs.count { (r, p) -> actual[r][p] in 0 until table[r][p] }

    /** Sorted actual - reference delays, over pairs that both reached. */
    fun lags(table: List<LongArray>, priority: Priority? = null): List<Long> = pairs
        .filter { (r, p) -> (priority == null || writes[r].priority == priority) && actual[r][p] >= 0 && table[r][p] >= 0 }
        .map { (r, p) -> actual[r][p] - table[r][p] }
        .sorted()

    /** The pair that is last to arrive under [table]. */
    fun lastPair(table: List<LongArray>): Pair<Int, Int> = pairs.maxWith(compareBy({ (r, p) -> table[r][p] }, { (r, p) -> -r * 100_000 - p }))

    fun t90(priority: Priority, table: List<LongArray>): Long? {
        val needed = ceil(0.9 * result.phones.size).toInt()
        val times = writes.indices.filter { writes[it].priority == priority }.map { r ->
            val d = table[r].filter { it >= 0 }.map { it - writes[r].atMillis }.sorted()
            if (d.size >= needed) d[needed - 1] else Long.MAX_VALUE
        }.sorted()
        return times.getOrNull((times.size - 1) / 2)?.takeIf { it != Long.MAX_VALUE }
    }

    /**
     * Step by step, between the time an ideal protocol would have delivered
     * record r to phone p and the time it really arrived: was p alone, among
     * phones without the record, or in range of phones that already had it?
     */
    fun trace(r: Int, p: Int): String {
        val from = ideal[r][p]
        val to = actual[r][p]
        val parts = mutableListOf<Pair<String, Int>>()
        for (k in (from / 1000).toInt()..((to - 1) / 1000).toInt().coerceAtMost(oracle.neighbours.size - 1)) {
            val near = oracle.neighbours[k][p]
            val holders = near.count { q -> actual[r][q] in 0..k * 1000L }
            val kind = when {
                near.isEmpty() -> "alone"
                holders == 0 -> "near ${near.size} without it"
                else -> "near $holders holding it"
            }
            val label = kind.replace(Regex("\\d+"), "#")
            if (parts.isNotEmpty() && parts.last().first.replace(Regex("\\d+"), "#") == label) {
                parts[parts.size - 1] = parts.last().first to parts.last().second + 1
            } else {
                parts += kind to 1
            }
        }
        return "record ${writes[r].id} (${writes[r].priority}, written ${s(writes[r].atMillis)} s) to phone ${result.phones[p].number}: " +
            "ideal ${s(from)} s, actual ${s(to)} s; " + parts.joinToString("; ") { "${it.second} s ${it.first}" }
    }
}

private fun s(ms: Long?) = ms?.let { String.format(Locale.ROOT, "%.1f", it / 1000.0) } ?: "-"
private fun List<Long>.q(f: Double) = if (isEmpty()) null else this[((size - 1) * f).toInt()]
private fun List<Long>.mean() = if (isEmpty()) null else average().toLong()

/**
 * Runs the scenarios and prints, per run, where the convergence time went, and
 * a step-by-step trace of the worst and the last (record, phone) pair. A tool
 * for finding out why a run is slow; not part of the benchmark.
 */
fun diagnose(scenarios: List<Scenario>, threads: Int, out: File) {
    val pool = if (threads > 1) WorkerPool(threads) else null
    val rows = mutableListOf(
        "scenario,phones,seed,break,actual_conv_s,instant_conv_s,instant_alone_s,ideal_conv_s,paced_conv_s," +
            "lag_ideal_p50_s,lag_ideal_p95_s,lag_ideal_max_s,lag_paced_p50_s,lag_paced_p95_s," +
            "sos_t90_s,normal_t90_s,sos_t90_paced_s,normal_t90_paced_s,sos_lag_paced_mean_s,normal_lag_paced_mean_s," +
            "earlier_than_instant,earlier_than_ideal,earlier_than_paced",
    )
    try {
        for (scenario in scenarios) {
            lateinit var oracle: ContactOracle
            val result = Bench.run(scenario, pool ?: Workers.SEQUENTIAL) { scheduler, phones ->
                oracle = ContactOracle(scheduler, phones, scenario.radioRangeMeters).also { it.start(scenario.endMillis) }
            }
            // One hop: one latency plus the airtime of a 1 KB record.
            val d = Diagnosis(result, oracle, scenario.latencyMillis + 1_000 * 1_000 / scenario.bytesPerSecond)
            val (lr, lp) = d.lastPair(d.instant)
            val alone = oracle.aloneMillis(lp, maxOf(d.lastEdit, d.writes[lr].atMillis), maxOf(d.lastEdit, d.instant[lr][lp]))
            val lagIdeal = d.lags(d.ideal)
            val lagPaced = d.lags(d.paced)
            val row = listOf(
                scenario.name, scenario.phones, scenario.seed, scenario.linkBreakRate,
                s(d.converged(d.actual)), s(d.converged(d.instant)), s(alone), s(d.converged(d.ideal)), s(d.converged(d.paced)),
                s(lagIdeal.q(0.5)), s(lagIdeal.q(0.95)), s(lagIdeal.lastOrNull()), s(lagPaced.q(0.5)), s(lagPaced.q(0.95)),
                s(d.t90(Priority.SOS, d.actual)), s(d.t90(Priority.NORMAL, d.actual)),
                s(d.t90(Priority.SOS, d.paced)), s(d.t90(Priority.NORMAL, d.paced)),
                s(d.lags(d.paced, Priority.SOS).mean()), s(d.lags(d.paced, Priority.NORMAL).mean()),
                d.earlier(d.instant), d.earlier(d.ideal), d.earlier(d.paced),
            ).joinToString(",")
            rows += row
            println(row)
            println("  runs.csv row: " + Bench.runsRow(result))
            // The pair the protocol delayed most, compared with an ideal push protocol.
            val worst = d.pairs.filter { (r, p) -> d.actual[r][p] >= 0 && d.ideal[r][p] >= 0 }
                .maxWith(compareBy({ (r, p) -> d.actual[r][p] - d.ideal[r][p] }, { (r, p) -> -r * 100_000 - p }))
            println("  worst: " + d.trace(worst.first, worst.second))
            val (ar, ap) = d.lastPair(d.actual)
            println("  last:  " + d.trace(ar, ap))
        }
    } finally {
        pool?.close()
    }
    out.writeText(rows.joinToString("\n", postfix = "\n"))
}
