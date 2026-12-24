package reliefmesh.simulator

import reliefmesh.engine.record.Priority
import reliefmesh.engine.record.Record
import reliefmesh.engine.record.RecordId
import kotlin.math.ceil

/**
 * Records what happens in one run, for the benchmarks (ADR-016).
 *
 * The core is one table: for every record written, the virtual time it first
 * reached each phone. Convergence, spread curves and lost records all come
 * from it. Counters add up messages, bytes and faults as they happen.
 *
 * It is a passive [LinkObserver]: it reads, and changes nothing in the run.
 * Call [written] whenever the scenario writes a record.
 */
class MetricsRecorder(private val scheduler: Scheduler, private val phones: List<SimPhone>) : LinkObserver {
    /** One written record and, per phone (by index in [phones]), when it first held it; -1 = not yet. */
    class Written(val id: RecordId, val priority: Priority, val atMillis: Long, val writer: Int, val arrivals: LongArray)

    private val written = mutableListOf<Written>()

    /** Every record written so far, in write order. Read only; for diagnostics. */
    val writes: List<Written> get() = written
    private val byId = HashMap<RecordId, Written>() // looked up only, never iterated (design rule 7)
    private val indexOfNumber = HashMap<Int, Int>().apply { phones.forEachIndexed { i, p -> put(p.number, i) } }

    var syncsStarted = 0L
        private set
    var messagesSent = 0L
        private set
    var bytesSent = 0L
        private set
    var recordsSent = 0L
        private set

    /** Records that full-state sync would have sent in the same syncs: each side's whole store. */
    var fullStateRecords = 0L
        private set
    var redundantRecords = 0L
        private set
    var linkBreaks = 0L
        private set

    /** Records delivered that no scenario write explains; must stay 0. */
    var unknownRecords = 0L
        private set

    /** The scenario wrote [record] on [phone], now. */
    fun written(phone: SimPhone, record: Record) {
        val arrivals = LongArray(phones.size) { -1 }
        val writer = indexOfNumber.getValue(phone.number)
        arrivals[writer] = scheduler.nowMillis
        val entry = Written(record.id, record.priority, scheduler.nowMillis, writer, arrivals)
        written += entry
        byId[record.id] = entry
    }

    override fun syncStarted(a: SimPhone, b: SimPhone) {
        syncsStarted++
        fullStateRecords += a.replica.records.size + b.replica.records.size
    }

    override fun messageSent(from: SimPhone, bytes: Int, records: Int) {
        messagesSent++
        bytesSent += bytes
        recordsSent += records
    }

    override fun linkBroke() {
        linkBreaks++
    }

    override fun recordsDelivered(to: SimPhone, newRecords: List<RecordId>, redundant: Int) {
        redundantRecords += redundant
        val phone = indexOfNumber.getValue(to.number)
        for (id in newRecords) {
            val entry = byId[id]
            if (entry == null) {
                unknownRecords++
            } else if (entry.arrivals[phone] < 0) {
                entry.arrivals[phone] = scheduler.nowMillis
            }
        }
    }

    /** Sums up the run, checking the arrival table against what each phone really holds. */
    fun summarize(): RunSummary {
        val writtenIds = written.map { it.id }.toSet()
        var missing = 0L
        var duplicated = 0L
        var bookkeepingErrors = 0L
        phones.forEachIndexed { p, phone ->
            val held = phone.replica.records.map { it.id }
            duplicated += held.size - held.toSet().size // the same id twice
            duplicated += held.count { it !in writtenIds } // a record nobody wrote
            for (entry in written) {
                val holds = phone.replica[entry.id] != null
                if (!holds) missing++
                if (holds != (entry.arrivals[p] >= 0)) bookkeepingErrors++
            }
        }
        val converged = if (written.isEmpty() || written.any { e -> e.arrivals.any { it < 0 } }) {
            null
        } else {
            written.maxOf { e -> e.arrivals.max() }
        }
        return RunSummary(
            records = written.size,
            sosRecords = written.count { it.priority == Priority.SOS },
            lastEditMillis = written.maxOfOrNull { it.atMillis } ?: 0,
            convergedMillis = converged,
            missingAtEnd = missing,
            duplicated = duplicated,
            bookkeepingErrors = bookkeepingErrors + unknownRecords,
            sosT90Millis = medianT90(Priority.SOS),
            normalT90Millis = medianT90(Priority.NORMAL),
        )
    }

    /**
     * The spread curve for records of [priority]: for each time in [sinceCreationMillis],
     * the average share of phones (0 to 100) holding a record that long after it was
     * written. Null if no record has this priority.
     */
    fun coverageCurve(priority: Priority, sinceCreationMillis: List<Long>): List<Double>? {
        val entries = written.filter { it.priority == priority }
        if (entries.isEmpty()) return null
        // All (record, phone) delays, sorted once; each point is then a binary search.
        val delays = entries.flatMap { e -> e.arrivals.filter { it >= 0 }.map { it - e.atMillis } }.sorted()
        val pairs = entries.size.toDouble() * phones.size
        return sinceCreationMillis.map { t -> 100.0 * countAtMost(delays, t) / pairs }
    }

    /** How many values in the sorted list [sorted] are <= [limit]. */
    private fun countAtMost(sorted: List<Long>, limit: Long): Int {
        var low = 0
        var high = sorted.size
        while (low < high) {
            val mid = (low + high) / 2
            if (sorted[mid] <= limit) low = mid + 1 else high = mid
        }
        return low
    }

    /** Median over records of [priority] of the time until 90% of phones held it; null if most never got there. */
    private fun medianT90(priority: Priority): Long? {
        val needed = ceil(0.9 * phones.size).toInt()
        val times = written.filter { it.priority == priority }.map { e ->
            val delays = e.arrivals.filter { it >= 0 }.map { it - e.atMillis }.sorted()
            if (delays.size >= needed) delays[needed - 1] else Long.MAX_VALUE
        }.sorted()
        if (times.isEmpty()) return null
        return times[(times.size - 1) / 2].takeIf { it != Long.MAX_VALUE }
    }
}

/** What one run came to. Times are virtual milliseconds since the run started. */
data class RunSummary(
    val records: Int,
    val sosRecords: Int,
    val lastEditMillis: Long,
    /** When the last phone got its last record; null if some phone never did. */
    val convergedMillis: Long?,
    /** (phone, record) pairs still missing at the end of the run. */
    val missingAtEnd: Long,
    /** Records held twice, or held but never written. */
    val duplicated: Long,
    /** Disagreements between the arrival table and the phones' stores; must be 0. */
    val bookkeepingErrors: Long,
    val sosT90Millis: Long?,
    val normalT90Millis: Long?,
) {
    val convergenceAfterLastEditMillis: Long? get() = convergedMillis?.let { it - lastEditMillis }
}
