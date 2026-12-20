package reliefmesh.engine.clock

/**
 * Where the engine gets "the current time" from.
 *
 * The engine never reads the system clock itself (design rule 2). Instead a
 * Clock is passed in:
 * - the Android app passes one that reads the phone's real clock,
 * - tests and the simulator pass a fake one they can move by hand.
 */
fun interface Clock {
    /** Physical time in milliseconds since 1970-01-01 UTC (Unix epoch). */
    fun nowMillis(): Long
}
