package reliefmesh.engine.clock

/** A clock for tests: time only changes when the test says so. */
class FakeClock(var timeMillis: Long = 0) : Clock {
    override fun nowMillis(): Long = timeMillis

    fun advance(millis: Long) {
        timeMillis += millis
    }
}
