package reliefmesh.simulator

/**
 * The contact graph of a run, one snapshot per mobility step, and the best any
 * protocol could do on it (ADR-020).
 *
 * Mobility decides links once per step from positions and outages, and they
 * stay fixed until the next step. A probe 1 ms after each step reads the same
 * positions and outages and records which phones were connected (directly or
 * through others) during that step.
 *
 * The oracle spreads each record instantly to every phone connected to a phone
 * that has it: no latency, no bandwidth, no Hello or Done. A real message only
 * arrives over a link that is open when it arrives, so no protocol can deliver
 * earlier than the oracle. Actual - oracle is the protocol's own delay.
 *
 * Passive: it only reads positions and outages, so a run is the same with or
 * without it. [stepMillis] must match the [Mobility] step.
 */
class ContactOracle(
    private val scheduler: Scheduler,
    private val phones: List<SimPhone>,
    private val rangeMeters: Double,
    private val stepMillis: Long = 1_000,
) {
    init {
        require(stepMillis > 1) { "step must be longer than the 1 ms probe offset" }
    }

    /** components[k][p]: the connected group of phone p during step k. */
    private val components = mutableListOf<IntArray>()

    /** degrees[k][p]: how many phones p had in range during step k (0 = alone or offline). */
    private val degrees = mutableListOf<IntArray>()

    /** neighbours[k][p]: the phones in range of p during step k, in index order. */
    val neighbours = mutableListOf<Array<IntArray>>()

    /** Schedules a snapshot 1 ms after every mobility step until [endMillis]. Call before the run starts. */
    fun start(endMillis: Long) {
        var t = 1L
        while (t < endMillis) {
            scheduler.at(t) { snapshot() }
            t += stepMillis
        }
    }

    private fun snapshot() {
        val n = phones.size
        val parent = IntArray(n) { it }
        fun find(x: Int): Int {
            var r = x
            while (parent[r] != r) r = parent[r]
            var y = x
            while (parent[y] != r) { val next = parent[y]; parent[y] = r; y = next }
            return r
        }
        val degree = IntArray(n)
        val adjacent = Array(n) { mutableListOf<Int>() }
        val range2 = rangeMeters * rangeMeters
        for (i in 0 until n) {
            if (!phones[i].online) continue
            for (j in i + 1 until n) {
                if (phones[j].online && phones[i].position.distanceSquaredTo(phones[j].position) <= range2) {
                    degree[i]++
                    degree[j]++
                    adjacent[i] += j
                    adjacent[j] += i
                    parent[find(i)] = find(j)
                }
            }
        }
        components += IntArray(n) { find(it) }
        degrees += degree
        neighbours += Array(n) { adjacent[it].sorted().toIntArray() }
    }

    /**
     * An ideal push protocol: a phone forwards a record the moment it has it,
     * and each hop costs [hopMillis] (one latency plus one record's airtime).
     * Within a step, links are fixed, so this is a shortest-time search.
     */
    fun idealArrivals(writer: Int, writtenAt: Long, hopMillis: Long): LongArray {
        val n = phones.size
        val at = LongArray(n) { -1 }
        at[writer] = writtenAt
        for (k in (writtenAt / stepMillis).toInt() until neighbours.size) {
            val stepStart = k * stepMillis
            val stepEnd = stepStart + stepMillis
            // Phones that hold it by now, keyed by when they can first send: Dijkstra with equal edge costs.
            val queue = java.util.PriorityQueue<Pair<Long, Int>>(compareBy({ it.first }, { it.second }))
            for (p in 0 until n) if (at[p] in 0 until stepEnd) queue += maxOf(at[p], stepStart) to p
            while (queue.isNotEmpty()) {
                val (t, p) = queue.poll()
                if (t > maxOf(at[p], stepStart)) continue
                val arrive = t + hopMillis
                if (arrive >= stepEnd) continue
                for (q in neighbours[k][p]) {
                    if (at[q] < 0 || arrive < at[q]) {
                        at[q] = arrive
                        queue += arrive to q
                    }
                }
            }
        }
        return at
    }

    /**
     * The step 2.7 design's pace: resyncs started only on mobility ticks, so a
     * record moved at most about one hop per step. A phone that has it before
     * tick k reaches its neighbours at tick k. A reference, not a strict bound:
     * a sync can carry a record that arrived a few milliseconds after it began.
     */
    fun tickPacedArrivals(writer: Int, writtenAt: Long): LongArray {
        val n = phones.size
        val at = LongArray(n) { -1 }
        at[writer] = writtenAt
        for (k in (writtenAt / stepMillis).toInt() + 1 until neighbours.size) {
            val tick = k * stepMillis
            val newly = mutableListOf<Int>()
            for (p in 0 until n) if (at[p] in 0 until tick) for (q in neighbours[k][p]) if (at[q] < 0) newly += q
            for (q in newly) at[q] = tick
        }
        return at
    }

    /**
     * The contact limit: the earliest each phone could hold a write made on
     * [writer] at [writtenAt], spreading instantly through every path; -1 = never.
     */
    fun contactLimit(writer: Int, writtenAt: Long): LongArray {
        val n = phones.size
        val at = LongArray(n) { -1 }
        at[writer] = writtenAt
        val reached = BooleanArray(n)
        for (k in (writtenAt / stepMillis).toInt() until components.size) {
            val comp = components[k]
            reached.fill(false)
            for (p in 0 until n) if (at[p] >= 0) reached[comp[p]] = true
            val t = maxOf(writtenAt, k * stepMillis)
            for (p in 0 until n) if (at[p] < 0 && reached[comp[p]]) at[p] = t
        }
        return at
    }

    /** Of the time [from, until) phone p spent waiting, how much it had nobody in range (ms). */
    fun aloneMillis(p: Int, from: Long, until: Long): Long {
        var alone = 0L
        var t = from
        while (t < until) {
            val k = (t / stepMillis).toInt()
            val stepEnd = minOf(until, (k + 1) * stepMillis)
            if (k >= degrees.size || degrees[k][p] == 0) alone += stepEnd - t
            t = stepEnd
        }
        return alone
    }
}
