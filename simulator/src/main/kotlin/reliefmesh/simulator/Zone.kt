package reliefmesh.simulator

import kotlin.random.Random

/** A point in a zone, in metres from its south-west corner. */
data class Position(val x: Double, val y: Double) {
    fun distanceSquaredTo(other: Position): Double {
        val dx = x - other.x
        val dy = y - other.y
        return dx * dx + dy * dy
    }
}

/**
 * The rectangle phones move in. Its walls reflect: a phone that would step out
 * bounces back in, as if it hit a wall.
 */
class Zone(val widthMeters: Double, val heightMeters: Double) {
    init {
        require(widthMeters > 0 && heightMeters > 0) { "zone must have positive size" }
    }

    fun randomPosition(random: Random): Position =
        Position(random.nextDouble() * widthMeters, random.nextDouble() * heightMeters)

    companion object {
        /**
         * Folds [value] into 0..[max] by bouncing off both walls. Works for any
         * value, however far outside, so one bounce per step is not required.
         */
        fun reflect(value: Double, max: Double): Double {
            val period = 2 * max
            var folded = value % period
            if (folded < 0) folded += period
            return if (folded <= max) folded else period - folded
        }
    }

    /** The position after bouncing [position]'s coordinates back inside the zone. */
    fun reflected(x: Double, y: Double): Position = Position(reflect(x, widthMeters), reflect(y, heightMeters))
}
