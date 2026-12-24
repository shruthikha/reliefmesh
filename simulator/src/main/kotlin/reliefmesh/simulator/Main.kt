package reliefmesh.simulator

import reliefmesh.engine.sync.Workers
import java.io.File

/**
 * Entry point.
 *
 *     bench [--quick] [--threads N] [--out DIR]
 *
 * runs the benchmark suite (ADR-016) and writes runs.csv, spread.csv and
 * cost.csv to DIR (default docs/bench). runs.csv and spread.csv depend only on
 * the scenarios and seeds, so they are the same on every machine and with any
 * thread count; cost.csv holds wall-clock times, which are not.
 */
fun main(args: Array<String>) {
    if (args.firstOrNull() == "diagnose") {
        // DIAGNOSTIC (step 2.8): diagnose <phones> <seedFrom> <seedTo> [break] [resyncMs] <out.csv>
        val phones = args[1].toInt()
        val seeds = args[2].toLong()..args[3].toLong()
        val rate = if (args.size > 5) args[4].toDouble() else 0.0
        val resync = if (args.size > 6) args[5].toLong() else 10_000
        val scenarios = seeds.map {
            if (rate > 0) {
                Scenario("failures", phones, it, linkBreakRate = rate, outageChance = 0.002, resyncMillis = resync)
            } else {
                Scenario("baseline", phones, it, resyncMillis = resync)
            }
        }
        diagnose(scenarios, Runtime.getRuntime().availableProcessors(), File(args.last()))
        return
    }
    if (args.firstOrNull() != "bench") {
        println("Usage: bench [--quick] [--threads N] [--out DIR]")
        return
    }
    val quick = "--quick" in args
    val threads = args.valueAfter("--threads")?.toInt() ?: Runtime.getRuntime().availableProcessors()
    val out = File(args.valueAfter("--out") ?: "docs/bench")
    out.mkdirs()

    val scenarios = Bench.suite(quick)
    println("Running ${scenarios.size} scenarios on $threads threads, writing to ${out.path}")
    val runs = mutableListOf(Bench.RUNS_HEADER)
    val spread = mutableListOf(Bench.SPREAD_HEADER)
    val cost = mutableListOf(Bench.COST_HEADER)

    val pool = if (threads > 1) WorkerPool(threads) else null
    try {
        scenarios.forEachIndexed { i, scenario ->
            val result = Bench.run(scenario, pool ?: Workers.SEQUENTIAL)
            runs += Bench.runsRow(result)
            spread += Bench.spreadRows(result)
            cost += Bench.costRow(result, threads)
            val s = result.summary
            println(
                "[${i + 1}/${scenarios.size}] ${scenario.name} phones=${scenario.phones} seed=${scenario.seed} " +
                    "break=${scenario.linkBreakRate}: converged ${s.convergenceAfterLastEditMillis?.let { "${it / 1000.0} s after last edit" } ?: "NO"}, " +
                    "missing ${s.missingAtEnd}, duplicated ${s.duplicated}, wall ${result.wallMillis / 1000.0} s",
            )
        }
    } finally {
        pool?.close()
    }

    File(out, "runs.csv").writeText(runs.joinToString("\n", postfix = "\n"))
    File(out, "spread.csv").writeText(spread.joinToString("\n", postfix = "\n"))
    File(out, "cost.csv").writeText(cost.joinToString("\n", postfix = "\n"))
    println("Done.")
}

private fun Array<String>.valueAfter(flag: String): String? = indexOf(flag).takeIf { it >= 0 }?.let { getOrNull(it + 1) }
