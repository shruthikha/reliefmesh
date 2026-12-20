package reliefmesh.simulator

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/**
 * A seeded random walk for one phone. Each step the phone picks a random
 * heading and moves at its own fixed speed. Speed is chosen once, at
 * construction, from [minSpeed]..[maxSpeed] metres per second.
 */
class Walker(
    private val zone: Zone,
    private val random: Random,
    minSpeed: Double,
    maxSpeed: Double,
    private val stepSeconds: Double,
) {
    init {
        require(minSpeed >= 0 && maxSpeed >= minSpeed) { "speeds must satisfy 0 <= min <= max" }
        require(stepSeconds > 0) { "step must be positive" }
    }

    private val speed = minSpeed + random.nextDouble() * (maxSpeed - minSpeed)

    /** The next position after one step from [from]. */
    fun next(from: Position): Position {
        val heading = random.nextDouble() * 2 * PI
        val distance = speed * stepSeconds
        return zone.reflected(from.x + cos(heading) * distance, from.y + sin(heading) * distance)
    }

    /** A starting position, drawn from this walker's own random numbers. */
    fun startPosition(): Position = zone.randomPosition(random)
}

/**
 * Moves the phones and decides which links exist. Every [stepMillis] the
 * scheduler runs a tick: each phone takes one walk step, then every pair is
 * checked. Pairs within [radioRangeMeters] get a link (started if none is
 * open); pairs that have moved apart lose theirs (closed, in-flight messages
 * dropped, ADR-010).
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
) {
    init {
        require(radioRangeMeters >= 0) { "radio range must not be negative" }
        require(stepMillis > 0) { "step must be positive" }
        require(outageChancePerStep in 0.0..1.0) { "outage chance must be between 0 and 1" }
        require(!outageSteps.isEmpty() && outageSteps.first >= 1) { "outages must last at least one step" }
    }

    /** Outage draws, seeded separately from the walks so walks do not change with outage settings. */
    private val outageRandom = Random(seed * 7_919L + 17)

    /** Steps each phone stays offline for, by index; zero means online. */
    private val offlineStepsLeft = IntArray(phones.size)

    /** Once false, no tick runs again and no new links start. Links already open run until they end. */
    private var running = true

    private val walkers: List<Walker> = phones.map { phone ->
        Walker(
            zone,
            Random(seed * 1_000_003L + phone.number),
            minSpeedMetresPerSecond,
            maxSpeedMetresPerSecond,
            stepMillis / 1000.0,
        )
    }

    /** links[i][j] for i < j: the link between phones i and j, or null when none exists. */
    private val links = Array(phones.size) { arrayOfNulls<SimLink>(phones.size) }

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
            } else if (outageRandom.nextDouble() < outageChancePerStep) {
                offlineStepsLeft[i] = outageSteps.random(outageRandom)
            }
            phones[i].online = offlineStepsLeft[i] == 0
        }
    }

    private fun updateLinks() {
        val rangeSquared = radioRangeMeters * radioRangeMeters
        for (i in phones.indices) {
            for (j in i + 1 until phones.size) {
                val usable = phones[i].online && phones[j].online &&
                    phones[i].position.distanceSquaredTo(phones[j].position) <= rangeSquared
                val link = links[i][j]
                if (usable) {
                    if (link == null || !link.isOpen) {
                        links[i][j] = SimLink(scheduler, phones[i], phones[j], latency, faults).also { it.start() }
                    }
                } else if (link != null) {
                    link.close()
                    links[i][j] = null
                }
            }
        }
    }
}
