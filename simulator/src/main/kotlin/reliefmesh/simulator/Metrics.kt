package reliefmesh.simulator

import reliefmesh.engine.record.Priority
import reliefmesh.engine.record.Record
import reliefmesh.engine.record.RecordId
import kotlin.math.ceil

/**
 * Records what happens in one run, for the benchmarks (ADR-016, ADR-020).
 *
 * The core is one table: for every write (a new record, or an edit to one),
 * the virtual time it first reached each phone. A phone holds a write once its
 * copy of the record includes it or something newer: merging in the record as
 * it was right after the write changes nothing. So an edit counts as arrived
 * only when the edit itself has, and an edit that a later one replaced (last
 * writer wins) counts as arrived when the later one does (ADR-007, ADR-020). Convergence, spread curves, lost
 * writes and matched SOS pairs all come from this table. Counters add up
 * messages, bytes and faults as they happen.
 *
 * It is a passive [LinkObserver]: it reads, and changes nothing in the run.
 * Call [written] whenever the scenario writes.
 */
class MetricsRecorder(private val scheduler: Scheduler, private val phones: List<SimPhone>) : LinkObserver {
    enum class Kind { CREATE, EDIT }

    /**
     * One write: [state] is the record as it was right after it. [pair] numbers
     * a matched SOS/normal pair (both written by one phone at one moment), or
     * is -1. Per phone (by index in [phones]): when it first held the write; -1 = not yet.
     */
    class Written(
        val id: RecordId,
        val state: Record,
        val priority: Priority,
        val kind: Kind,
        val pair: Int,
        val atMillis: Long,
        val writer: Int,
        val arrivals: LongArray,
    )

    private val written = mutableListOf<Written>()

    /** Every write so far, in write order. Read only. */
    val writes: List<Written> get() = written

    // Looked up only, never iterated (design rule 7). Each list is in write order.
    private val byId = HashMap<RecordId, MutableList<Written>>()
    private val indexOfNumber = HashMap<Int, Int>().apply { phones.forEachIndexed { i, p -> put(p.number, i) } }

    var syncsStarted = 0L
        private set
    var messagesSent = 0L
        private set
    var bytesSent = 0L
        private set

    /** Bytes of messages that carried no records: Hello and Done (ADR-021 dots make Hellos bigger). */
    var controlBytesSent = 0L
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

    /** The scenario wrote [record] on [phone], now: a new record, or an edit of one ([kind]). */
    fun written(phone: SimPhone, record: Record, kind: Kind = Kind.CREATE, pair: Int = -1) {
        val arrivals = LongArray(phones.size) { -1 }
        val writer = indexOfNumber.getValue(phone.number)
        arrivals[writer] = scheduler.nowMillis
        val entry = Written(record.id, record, record.priority, kind, pair, scheduler.nowMillis, writer, arrivals)
        written += entry
        val entries = byId.getOrPut(record.id) { mutableListOf() }
        // Earlier writes this write overwrites have arrived here too, even if never delivered:
        // the phone's copy includes them (merging them in changes nothing).
        val copy = phone.replica[record.id] ?: record
        for (earlier in entries) {
            if (earlier.arrivals[writer] < 0 && includes(copy, earlier)) earlier.arrivals[writer] = scheduler.nowMillis
        }
        entries += entry
    }

    override fun syncStarted(a: SimPhone, b: SimPhone) {
        syncsStarted++
        fullStateRecords += a.replica.records.size + b.replica.records.size
    }

    override fun messageSent(from: SimPhone, bytes: Int, records: Int) {
        messagesSent++
        bytesSent += bytes
        if (records == 0) controlBytesSent += bytes
        recordsSent += records
    }

    override fun linkBroke() {
        linkBreaks++
    }

    override fun recordsDelivered(to: SimPhone, changed: List<RecordId>, redundant: Int) {
        redundantRecords += redundant
        val phone = indexOfNumber.getValue(to.number)
        for (id in changed) {
            val entries = byId[id]
            if (entries == null) {
                unknownRecords++
                continue
            }
            val held = to.replica[id] ?: continue
            for (entry in entries) {
                if (entry.arrivals[phone] < 0 && includes(held, entry)) entry.arrivals[phone] = scheduler.nowMillis
            }
        }
    }

    /** True if [phone] holds [entry]. */
    private fun holds(phone: SimPhone, entry: Written): Boolean = phone.replica[entry.id]?.let { includes(it, entry) } == true

    /** True if [copy] already includes the write [entry], or something newer: merging it in changes nothing. */
    private fun includes(copy: Record, entry: Written): Boolean = try {
        copy.mergeWith(entry.state) == copy
    } catch (e: Exception) {
        false // a conflicting copy holds neither
    }

    /**
     * Sums up the run, checking the arrival table against what each phone
     * really holds. With an [oracle], it also works out the contact limit:
     * when the run could have converged at best, given who was in reach of whom.
     */
    fun summarize(oracle: ContactOracle? = null): RunSummary {
        val writtenIds = byId.keys
        var missing = 0L
        var duplicated = 0L
        var bookkeepingErrors = 0L
        phones.forEachIndexed { p, phone ->
            val held = phone.replica.records.map { it.id }
            duplicated += held.size - held.toSet().size // the same id twice
            duplicated += held.count { it !in writtenIds } // a record nobody wrote
            for (entry in written) {
                val holds = holds(phone, entry)
                if (!holds) missing++
                if (holds != (entry.arrivals[p] >= 0)) bookkeepingErrors++
            }
        }
        val converged = if (written.isEmpty() || written.any { e -> e.arrivals.any { it < 0 } }) {
            null
        } else {
            written.maxOf { e -> e.arrivals.max() }
        }

        // The contact limit, and how far each delivery came after it.
        var limitConverged: Long? = null
        val overheads = mutableListOf<Long>()
        if (oracle != null && written.isNotEmpty()) {
            val limits = written.map { oracle.contactLimit(it.writer, it.atMillis) }
            limitConverged = if (limits.any { row -> row.any { it < 0 } }) null else limits.maxOf { it.max() }
            written.forEachIndexed { r, e ->
                for (p in e.arrivals.indices) {
                    if (p != e.writer && e.arrivals[p] >= 0 && limits[r][p] >= 0) overheads += e.arrivals[p] - limits[r][p]
                }
            }
            overheads.sort()
        }

        return RunSummary(
            records = written.count { it.kind == Kind.CREATE },
            sosRecords = written.count { it.kind == Kind.CREATE && it.priority == Priority.SOS },
            edits = written.count { it.kind == Kind.EDIT },
            lastEditMillis = written.maxOfOrNull { it.atMillis } ?: 0,
            convergedMillis = converged,
            missingAtEnd = missing,
            duplicated = duplicated,
            bookkeepingErrors = bookkeepingErrors + unknownRecords,
            sosT90Millis = medianT90(Priority.SOS),
            normalT90Millis = medianT90(Priority.NORMAL),
            contactLimitMillis = limitConverged,
            overheadP50Millis = overheads.quantile(0.50),
            overheadP95Millis = overheads.quantile(0.95),
            pairs = matchedPairs(),
        )
    }

    /** The mixed records the scenario writes at random (not edits, not matched pairs). */
    private fun mixed(priority: Priority) = written.filter { it.kind == Kind.CREATE && it.pair < 0 && it.priority == priority }

    /**
     * The spread curve for mixed records of [priority]: for each time in [sinceCreationMillis],
     * the average share of phones (0 to 100) holding a record that long after it was
     * written. Null if no record has this priority.
     */
    fun coverageCurve(priority: Priority, sinceCreationMillis: List<Long>): List<Double>? {
        val entries = mixed(priority)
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

    /** Median over mixed records of [priority] of the time until 90% of phones held it; null if most never got there. */
    private fun medianT90(priority: Priority): Long? {
        val needed = ceil(0.9 * phones.size).toInt()
        val times = mixed(priority).map { e ->
            val delays = e.arrivals.filter { it >= 0 }.map { it - e.atMillis }.sorted()
            if (delays.size >= needed) delays[needed - 1] else Long.MAX_VALUE
        }.sorted()
        if (times.isEmpty()) return null
        return times[(times.size - 1) / 2].takeIf { it != Long.MAX_VALUE }
    }

    /**
     * For every matched pair and every other phone that got both: did the SOS
     * arrive first, at the same moment, or after the normal record?
     */
    private fun matchedPairs(): PairSummary {
        val byPair = written.filter { it.pair >= 0 }.groupBy { it.pair }.toSortedMap()
        var sosFirst = 0L
        var ties = 0L
        var normalFirst = 0L
        val leads = mutableListOf<Long>()
        for ((_, members) in byPair) {
            val sos = members.singleOrNull { it.priority == Priority.SOS } ?: continue
            val normal = members.singleOrNull { it.priority == Priority.NORMAL } ?: continue
            for (p in phones.indices) {
                if (p == sos.writer || sos.arrivals[p] < 0 || normal.arrivals[p] < 0) continue
                val lead = normal.arrivals[p] - sos.arrivals[p]
                when {
                    lead > 0 -> sosFirst++
                    lead == 0L -> ties++
                    else -> normalFirst++
                }
                leads += lead
            }
        }
        leads.sort()
        return PairSummary(byPair.size, sosFirst, ties, normalFirst, leads.quantile(0.50))
    }

    private fun List<Long>.quantile(f: Double): Long? = if (isEmpty()) null else this[((size - 1) * f).toInt()]
}

/** Matched SOS/normal pairs (ADR-020): per (pair, receiving phone), which arrived first. */
data class PairSummary(
    val pairs: Int,
    val sosFirst: Long,
    val ties: Long,
    val normalFirst: Long,
    /** Median of (normal arrival - SOS arrival) over those deliveries; positive means SOS first. */
    val sosLeadP50Millis: Long?,
) {
    val deliveries: Long get() = sosFirst + ties + normalFirst
}

/** What one run came to. Times are virtual milliseconds since the run started. */
data class RunSummary(
    /** New records written (mixed ones and both halves of every matched pair). */
    val records: Int,
    val sosRecords: Int,
    /** Edits to records that already existed. */
    val edits: Int,
    /** The last write of any kind. */
    val lastEditMillis: Long,
    /** When the last phone got its last write; null if some phone never did. */
    val convergedMillis: Long?,
    /** (phone, write) pairs still missing at the end of the run. */
    val missingAtEnd: Long,
    /** Records held twice, or held but never written. */
    val duplicated: Long,
    /** Disagreements between the arrival table and the phones' stores; must be 0. */
    val bookkeepingErrors: Long,
    val sosT90Millis: Long?,
    val normalT90Millis: Long?,
    /** When every phone could have had every write at best (the contact limit); null if never, or not worked out. */
    val contactLimitMillis: Long? = null,
    /** Median and 95th percentile, over deliveries, of arrival minus the contact limit. */
    val overheadP50Millis: Long? = null,
    val overheadP95Millis: Long? = null,
    val pairs: PairSummary = PairSummary(0, 0, 0, 0, null),
) {
    val convergenceAfterLastEditMillis: Long? get() = convergedMillis?.let { it - lastEditMillis }

    /** The contact limit, after the last edit: no protocol could converge sooner. */
    val contactLimitAfterLastEditMillis: Long? get() = contactLimitMillis?.let { maxOf(0, it - lastEditMillis) }

    /** Raw convergence minus the contact limit: the part the protocol is responsible for. */
    val overheadMillis: Long? get() = convergedMillis?.let { c -> contactLimitMillis?.let { maxOf(c, lastEditMillis) - maxOf(it, lastEditMillis) } }
}
