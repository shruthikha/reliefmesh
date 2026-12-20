package reliefmesh.engine.clock

/**
 * A Hybrid Logical Clock (Kulkarni et al., 2014) for one phone.
 *
 * It hands out timestamps that
 * - never go backwards on this phone, even if the phone's clock does,
 * - stay close to real time, and
 * - respect causality: once this phone has *seen* a timestamp from another
 *   phone, every timestamp it creates afterwards is bigger.
 *
 * Not thread-safe on purpose: the engine calls it only from its single
 * storage writer thread (design rule 6).
 *
 * @param clock where physical time comes from (injected, see [Clock]).
 * @param nodeId this phone's id, stamped into every timestamp.
 * @param maxDriftMillis how far ahead of our own clock a received timestamp
 *   may be. Anything further ahead is rejected, so one phone with a badly
 *   wrong clock cannot drag every clock in the mesh into the future.
 */
class HybridLogicalClock(
    private val clock: Clock,
    val nodeId: String,
    val maxDriftMillis: Long = DEFAULT_MAX_DRIFT_MILLIS,
) {
    init {
        require(nodeId.isNotBlank()) { "nodeId must not be blank" }
        require(maxDriftMillis > 0) { "maxDriftMillis must be positive" }
    }

    // The biggest timestamp this clock has handed out or seen so far.
    private var lastWallMillis: Long = 0
    private var lastCounter: Int = 0

    /** The most recent timestamp this clock produced. */
    val last: HlcTimestamp
        get() = HlcTimestamp(lastWallMillis, lastCounter, nodeId)

    /**
     * Timestamp for a local event, e.g. the user edits a record on this phone.
     *
     * Rule: use the bigger of (last wall time, physical time).
     * If that is still the last wall time, the physical clock did not move
     * forward, so bump the counter. Otherwise start the counter again at 0.
     */
    fun now(): HlcTimestamp {
        val physical = clock.nowMillis()
        val wall = maxOf(lastWallMillis, physical)

        lastCounter = if (wall == lastWallMillis) lastCounter + 1 else 0
        lastWallMillis = wall
        return last
    }

    /**
     * Update the clock after receiving [remote] from another phone, and return
     * the timestamp of this "receive" event.
     *
     * Rule: jump to the biggest wall time of (ours, theirs, physical). The
     * counter must then be bigger than every counter already used at that
     * wall time, so take the biggest one that applies and add 1.
     *
     * @throws ClockDriftException if [remote] is more than [maxDriftMillis]
     *   ahead of our physical clock. The clock is left unchanged.
     */
    fun receive(remote: HlcTimestamp): HlcTimestamp {
        val physical = clock.nowMillis()
        val drift = remote.wallMillis - physical
        if (drift > maxDriftMillis) {
            throw ClockDriftException(remote, physical, maxDriftMillis)
        }

        val wall = maxOf(lastWallMillis, remote.wallMillis, physical)
        lastCounter = when {
            wall == lastWallMillis && wall == remote.wallMillis -> maxOf(lastCounter, remote.counter) + 1
            wall == lastWallMillis -> lastCounter + 1
            wall == remote.wallMillis -> remote.counter + 1
            else -> 0 // physical time is ahead of both: a fresh millisecond
        }
        lastWallMillis = wall
        return last
    }

    companion object {
        /** One hour. Phones in a disaster may have no network time, so allow generous skew. */
        const val DEFAULT_MAX_DRIFT_MILLIS: Long = 60 * 60 * 1000
    }
}

/** A received timestamp was too far in the future to trust. */
class ClockDriftException(
    val remote: HlcTimestamp,
    val localPhysicalMillis: Long,
    val maxDriftMillis: Long,
) : IllegalStateException(
    "Remote timestamp $remote is ${remote.wallMillis - localPhysicalMillis} ms ahead of " +
        "local clock ($localPhysicalMillis); max allowed drift is $maxDriftMillis ms",
)
