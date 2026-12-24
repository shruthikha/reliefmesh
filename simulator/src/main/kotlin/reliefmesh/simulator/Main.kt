package reliefmesh.simulator

import reliefmesh.engine.sync.Workers
import java.io.File

/**
 * Entry point.
 *
 *     bench [--quick] [--threads N] [--out DIR] [--overwrite]
 *
 * runs the benchmark suite (ADR-016, ADR-020) and writes runs.csv, spread.csv
 * and cost.csv to DIR (default docs/bench/2.8), a row as soon as each run
 * finishes. It will not replace an existing runs.csv unless --overwrite is
 * given, so earlier results (docs/bench, step 2.7) are kept. runs.csv and
 * spread.csv depend only on the scenarios and seeds, so they are the same on
 * every machine and with any thread count; cost.csv holds wall-clock times,
 * which are not.
 *
 *     diagnose <phones> <seedFrom> <seedTo> [break] [resyncMs] <out.csv>
 *
 * takes benchmark runs apart against the contact limit (step 2.8, [diagnose]).
 */
fun main(args: Array<String>) {
    if (args.firstOrNull() == "diagnose") {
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
        println("Usage: bench [--quick] [--threads N] [--out DIR] [--overwrite]")
        println("       diagnose <phones> <seedFrom> <seedTo> [break] [resyncMs] <out.csv>")
        return
    }
    val quick = "--quick" in args
    val threads = args.valueAfter("--threads")?.toInt() ?: Runtime.getRuntime().availableProcessors()
    val out = File(args.valueAfter("--out") ?: "docs/bench/2.8")
    if (File(out, "runs.csv").exists() && "--overwrite" !in args) {
        println("${File(out, "runs.csv").path} exists; pass --overwrite to replace it, or --out another directory.")
        return
    }

    val scenarios = Bench.suite(quick)
    println("Running ${scenarios.size} scenarios on $threads threads, writing to ${out.path}")
    val pool = if (threads > 1) WorkerPool(threads) else null
    try {
        Bench.runSuite(scenarios, pool ?: Workers.SEQUENTIAL, threads, out) { i, result ->
            val scenario = result.scenario
            val s = result.summary
            println(
                "[${i + 1}/${scenarios.size}] ${scenario.name} phones=${scenario.phones} seed=${scenario.seed} " +
                    "break=${scenario.linkBreakRate} protocol=${scenario.protocol}: " +
                    "converged ${s.convergenceAfterLastEditMillis?.let { "${it / 1000.0} s after last edit" } ?: "NO"} " +
                    "(contact limit ${s.contactLimitAfterLastEditMillis?.let { "${it / 1000.0} s" } ?: "never"}), " +
                    "missing ${s.missingAtEnd}, duplicated ${s.duplicated}, wall ${result.wallMillis / 1000.0} s",
            )
        }
    } finally {
        pool?.close()
    }
    println("Done.")
}

private fun Array<String>.valueAfter(flag: String): String? = indexOf(flag).takeIf { it >= 0 }?.let { getOrNull(it + 1) }
