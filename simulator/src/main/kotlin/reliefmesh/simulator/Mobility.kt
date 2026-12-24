package reliefmesh.simulator

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random
import reliefmesh.engine.sync.Contact

/** How one phone moves, one step at a time, using its own seeded random numbers. */
interface Movement {
    /** A starting position. */
    fun startPosition(): Position

    /** The next position after one step from [from]. */
    fun next(from: Position): Position
}

/** Makes one [Movement] per phone. [Mobility] passes each phone its own [Random]. */
fun interface MovementModel {
    fun create(zone: Zone, random: Random, minSpeed: Double, maxSpeed: Double, stepSeconds: Double): Movement

    companion object {
        /** A new random heading every step (ADR-011). Phones stay close to where they started. */
        val RANDOM_WALK = MovementModel(::Walker)

        /** Walk straight to a random destination, pause, repeat (ADR-017). Phones cross the zone. */
        val RANDOM_WAYPOINT = MovementModel { zone, random, minSpeed, maxSpeed, stepSeconds ->
            WaypointWalker(zone, random, minSpeed, maxSpeed, stepSeconds)
        }
    }
}

/**
 * A seeded random walk for one phone. Each step the phone picks a random
 * heading and moves at its own fixed speed. Speed is chosen once, at
 * construction, from [minSpeed]..[maxSpeed] metres per second.
 *
 * Because the heading changes every step, the distance covered grows only with
 * the square root of time: about 9 m in two minutes at 1 m/s (ADR-017).
 */
class Walker(
    private val zone: Zone,
    private val random: Random,
    minSpeed: Double,
    maxSpeed: Double,
    private val stepSeconds: Double,
) : Movement {
    init {
        require(minSpeed >= 0 && maxSpeed >= minSpeed) { "speeds must satisfy 0 <= min <= max" }
        require(stepSeconds > 0) { "step must be positive" }
    }

    private val speed = minSpeed + random.nextDouble() * (maxSpeed - minSpeed)

    override fun next(from: Position): Position {
        val heading = random.nextDouble() * 2 * PI
        val distance = speed * stepSeconds
        return zone.reflected(from.x + cos(heading) * distance, from.y + sin(heading) * distance)
    }

    override fun startPosition(): Position = zone.randomPosition(random)
}

/**
 * The random waypoint model, the usual one in mobile-network research
 * (ADR-017): pick a random destination in the zone and a speed from
 * [minSpeed]..[maxSpeed], walk there in a straight line, pause for up to
 * [maxPauseSeconds], and repeat. Phones cross the zone, so groups that start
 * apart meet.
 */
class WaypointWalker(
    private val zone: Zone,
    private val random: Random,
    private val minSpeed: Double,
    private val maxSpeed: Double,
    private val stepSeconds: Double,
    private val maxPauseSeconds: Double = 30.0,
) : Movement {
    init {
        require(minSpeed > 0 && maxSpeed >= minSpeed) { "speeds must satisfy 0 < min <= max" }
        require(stepSeconds > 0) { "step must be positive" }
        require(maxPauseSeconds >= 0) { "pause must not be negative" }
    }

    private lateinit var destination: Position
    private var speed = 0.0
    private var pauseStepsLeft = 0

    override fun startPosition(): Position {
        val start = zone.randomPosition(random)
        newLeg()
        return start
    }

    override fun next(from: Position): Position {
        if (pauseStepsLeft > 0) {
            pauseStepsLeft--
            return from
        }
        val stepLength = speed * stepSeconds
        val dx = destination.x - from.x
        val dy = destination.y - from.y
        val remaining = sqrt(dx * dx + dy * dy)
        if (remaining <= stepLength) {
            // Arrived: rest a while, then head somewhere new.
            val arrived = destination
            pauseStepsLeft = (random.nextDouble() * maxPauseSeconds / stepSeconds).toInt()
            newLeg()
            return arrived
        }
        return Position(from.x + dx / remaining * stepLength, from.y + dy / remaining * stepLength)
    }

    private fun newLeg() {
        destination = zone.randomPosition(random)
        speed = minSpeed + random.nextDouble() * (maxSpeed - minSpeed)
    }
}

/**
 * Moves the phones and decides which links exist. Every [stepMillis] the
 * scheduler runs a tick: each phone takes one walk step, then every pair is
 * checked. Pairs within [radioRangeMeters] get a link (started if none is
 * open); pairs that have moved apart lose theirs (closed, in-flight messages
 * dropped, ADR-010).
 *
 * Resync (ADR-015): a link syncs once, when it starts. A pair that stays in
 * range starts a fresh sync on the next tick after its last one finished if
 * the two phones' summaries differ (one of them has learned something since).
 * If they agree, it resyncs every [resyncMillis] only while one of them holds
 * records its summary does not promise: records that arrived in a sync that
 * broke before Done. Otherwise the two stores are the same and there is
 * nothing to send.
 *
 * Sync on change (ADR-019, when [syncOnChange] is on): a phone that learns
 * something new (a record or an edit, by its own write or over a link) passes
 * it on at once instead of waiting for the next tick. Each of its other open
 * links gets a follow-up: a finished link restarts now; a link still syncing
 * restarts as soon as it finishes. So a link has at most one sync in flight
 * and one follow-up waiting, however much news arrives meanwhile. The tick
 * rules above stay, as a safety net.
 *
 * Hello deltas (ADR-022, when [helloDeltas] is on): a contact lasts from the
 * sync that opens a link until the link closes or breaks. Its two phones keep
 * a [Contact] each for all syncs in it, so follow-up Hellos send only what
 * changed. A new contact always starts with new, empty ones.
 *
 * Each phone has its own random numbers, seeded from [seed] and its number,
 * so one phone's walk does not depend on how many numbers another phone drew.
 */
class Mobility(
    private val scheduler: Scheduler,
    private val phones: List<SimPhone>,
    private val zone: Zone,
    seed: Long,
    private val radioRangeMeters: Double,
    private val latency: Latency,
    private val stepMillis: Long = 1_000,
    minSpeedMetresPerSecond: Double = 0.5,
    maxSpeedMetresPerSecond: Double = 1.5,
    private val faults: LinkFaults = LinkFaults.NONE,
    /** Chance, at each step, that an online phone switches off. */
    private val outageChancePerStep: Double = 0.0,
    /** How many steps an outage lasts, picked at random from this range. */
    private val outageSteps: IntRange = 1..1,
    /** A finished link whose phones' summaries agree resyncs this often, while either holds unpromised records. */
    private val resyncMillis: Long = 10_000,
    /** Hears what every link does, for metrics (ADR-016). */
    private val observer: LinkObserver = LinkObserver.NONE,
    /** How phones move; the random walk by default (ADR-011), random waypoint for benchmarks (ADR-017). */
    movement: MovementModel = MovementModel.RANDOM_WALK,
    /** Pass news on at once (ADR-019). Off: resync only on ticks, as in step 2.7. */
    private val syncOnChange: Boolean = true,
    /** Hello deltas within a contact (ADR-022). Off: every Hello is full, as in step 2.7. */
    private val helloDeltas: Boolean = true,
) {
    init {
        require(radioRangeMeters >= 0) { "radio range must not be negative" }
        require(stepMillis > 0) { "step must be positive" }
        require(outageChancePerStep in 0.0..1.0) { "outage chance must be between 0 and 1" }
        require(!outageSteps.isEmpty() && outageSteps.first >= 1) { "outages must last at least one step" }
        require(resyncMillis > 0) { "resync interval must be positive" }
    }

    /** Outage draws, seeded separately from the walks so walks do not change with outage settings. */
    private val outageRandom = Random(seed * 7_919L + 17)

    /** Steps each phone stays offline for, by index; zero means online. */
    private val offlineStepsLeft = IntArray(phones.size)

    /** Once false, no tick runs again and no new links start. Links already open run until they end. */
    private var running = true

    private val walkers: List<Movement> = phones.map { phone ->
        movement.create(
            zone,
            Random(seed * 1_000_003L + phone.number),
            minSpeedMetresPerSecond,
            maxSpeedMetresPerSecond,
            stepMillis / 1000.0,
        )
    }

    /** links[i][j] for i < j: the link between phones i and j, or null when none exists. */
    private val links = Array(phones.size) { arrayOfNulls<SimLink>(phones.size) }

    /** contacts[i][j] for i < j: phone i's and phone j's [Contact] for their current contact, while it lasts. */
    private val contacts = Array(phones.size) { arrayOfNulls<Pair<Contact, Contact>>(phones.size) }

    /** neighbours[i]: the phones i has an open link to, iterated in index order (design rule 7). */
    private val neighbours = Array(phones.size) { java.util.BitSet(phones.size) }

    /** followUp[i][j] for i < j: one of the two learned something the current sync may not carry. */
    private val followUp = Array(phones.size) { BooleanArray(phones.size) }

    /** restartQueued[i][j] for i < j: a restart event is already scheduled, so do not schedule another. */
    private val restartQueued = Array(phones.size) { BooleanArray(phones.size) }

    init {
        if (syncOnChange) phones.forEachIndexed { i, phone -> phone.onLocalWrite = { learned(i, via = null) } }
    }

    /** Outages from now on; [stopOutages] sets it to zero. */
    private var outageChance = outageChancePerStep

    /** How many times a phone has switched off. */
    var outagesStarted: Int = 0
        private set

    /** No new outages from now on. Phones already off come back when their outage ends. */
    fun stopOutages() {
        outageChance = 0.0
    }

    /** How many syncs have started, counting resyncs of a link that stayed open. */
    var syncsStarted: Int = 0
        private set

    /** How many links are open right now. */
    val openLinkCount: Int
        get() = links.sumOf { row -> row.count { it != null && it.isOpen } }

    /**
     * Places every phone and starts the links that are in range at time zero.
     * Call once, before running the scheduler.
     */
    fun start() {
        phones.forEachIndexed { i, phone -> phone.position = walkers[i].startPosition() }
        updateLinks()
        scheduler.after(stepMillis) { tick() }
    }

    /** Stops the ticks. Links already open run until they end; none new start. */
    fun stop() {
        running = false
    }

    private fun tick() {
        if (!running) return
        phones.forEachIndexed { i, phone -> phone.position = walkers[i].next(phone.position) }
        updateOutages()
        updateLinks()
        scheduler.after(stepMillis) { tick() }
    }

    /** Phones that are online may switch off for a few steps; offline phones come back when their time is up. */
    private fun updateOutages() {
        for (i in phones.indices) {
            if (offlineStepsLeft[i] > 0) {
                offlineStepsLeft[i]--
            } else if (outageRandom.nextDouble() < outageChance) {
                offlineStepsLeft[i] = outageSteps.random(outageRandom)
                outagesStarted++
            }
            phones[i].online = offlineStepsLeft[i] == 0
        }
    }

    private fun updateLinks() {
        val rangeSquared = radioRangeMeters * radioRangeMeters
        // Worked out once per tick, and only for phones a finished link asks about.
        val unpromised = arrayOfNulls<Boolean>(phones.size)
        fun holdsUnpromised(i: Int): Boolean = unpromised[i] ?: phones[i].holdsUnpromisedRecords().also { unpromised[i] = it }
        for (i in phones.indices) {
            for (j in i + 1 until phones.size) {
                val usable = phones[i].online && phones[j].online &&
                    phones[i].position.distanceSquaredTo(phones[j].position) <= rangeSquared
                val link = links[i][j]
                if (usable) {
                    if (link == null || !link.isOpen) {
                        // A new contact (first meeting, or the last link broke): new, empty contacts.
                        contacts[i][j] = if (helloDeltas) Contact() to Contact() else null
                        links[i][j] = startLink(i, j)
                    } else if (link.isFinished && needsResync(link, i, j, ::holdsUnpromised)) {
                        link.close() // finished, so nothing is queued or in flight
                        links[i][j] = startLink(i, j)
                    }
                } else if (link != null) {
                    link.close()
                    links[i][j] = null
                    contacts[i][j] = null
                    neighbours[i].clear(j)
                    neighbours[j].clear(i)
                }
            }
        }
    }

    private fun startLink(i: Int, j: Int): SimLink {
        syncsStarted++
        neighbours[i].set(j)
        neighbours[j].set(i)
        // This sync starts from what both phones know now; only news after this needs a follow-up.
        followUp[i][j] = false
        lateinit var link: SimLink
        link = SimLink(
            scheduler, phones[i], phones[j], latency, faults, observer,
            onLearned = { phone -> learned(if (phone === phones[i]) i else j, via = link) },
            onFinished = { if (followUp[i][j]) queueRestart(i, j) },
            contactA = contacts[i][j]?.first,
            contactB = contacts[i][j]?.second,
        )
        return link.also { it.start() }
    }

    /**
     * Phone [p] learned something new, by its own write or over the link [via].
     * Every other open link of p gets a follow-up (the link it came over does
     * not: that peer already has it).
     */
    private fun learned(p: Int, via: SimLink?) {
        if (!syncOnChange || !running) return
        val near = neighbours[p]
        var q = near.nextSetBit(0)
        while (q >= 0) {
            val i = minOf(p, q)
            val j = maxOf(p, q)
            val link = links[i][j]
            if (link != null && link !== via && link.isOpen) {
                followUp[i][j] = true
                if (link.isFinished) queueRestart(i, j)
            }
            q = near.nextSetBit(q + 1)
        }
    }

    /**
     * Restarts the link between i and j in a separate event at the current
     * time, not inside the delivery that caused it: no link is re-entered, and
     * all news learned in the same instant shares one restart.
     */
    private fun queueRestart(i: Int, j: Int) {
        if (restartQueued[i][j]) return
        restartQueued[i][j] = true
        scheduler.after(0) {
            restartQueued[i][j] = false
            val link = links[i][j]
            if (running && link != null && link.isOpen && link.isFinished && followUp[i][j]) {
                link.close() // finished, so nothing is queued or in flight
                links[i][j] = startLink(i, j)
            }
        }
    }

    /**
     * After a complete sync each phone has adopted the other's summary, so they
     * are equal. If they differ now, one phone has learned something since.
     *
     * If they are equal, the two stores can still differ only by records one
     * phone holds but its summary does not promise (they arrived in a sync that
     * broke before Done). Only then is the slow fallback resync worth it.
     */
    private fun needsResync(link: SimLink, i: Int, j: Int, holdsUnpromised: (Int) -> Boolean): Boolean {
        if (phones[i].replica.summary != phones[j].replica.summary) return true
        if (scheduler.nowMillis - link.startedAtMillis < resyncMillis) return false
        return holdsUnpromised(i) || holdsUnpromised(j)
    }

    /** True if this phone holds a record with an edit its summary does not cover (ADR-007). */
    private fun SimPhone.holdsUnpromisedRecords(): Boolean {
        val summary = replica.summary
        return replica.records.any { record -> record.version.entries.any { !summary.covers(it) } }
    }
}
