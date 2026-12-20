package reliefmesh.simulator

import reliefmesh.engine.clock.Clock
import reliefmesh.engine.clock.HybridLogicalClock
import reliefmesh.engine.crypto.PhoneIdentity
import reliefmesh.engine.record.Author
import reliefmesh.engine.sync.Replica

/**
 * One virtual phone: a [Replica] with its own identity and clock.
 *
 * The phone's key is derived from its [number], so the same number always gives
 * the same phone id on every run (design rule 7). Its [clock] should be the
 * scheduler's virtual clock, so the phone sees simulated time, not wall time.
 */
class SimPhone(val number: Int, clock: Clock) {
    private val identity = PhoneIdentity.fromSeed(number.toLong())

    val replica = Replica(Author(identity, HybridLogicalClock(clock, identity.nodeId)))

    val nodeId: String get() = identity.nodeId

    /** Where the phone is in its zone. [Mobility] moves it; links depend on it. */
    var position: Position = Position(0.0, 0.0)
        internal set

    /** False while the phone is switched off or out of reach. An offline phone has no links; its records stay. */
    var online: Boolean = true
        internal set

    override fun toString(): String = "SimPhone($number, $nodeId)"
}
