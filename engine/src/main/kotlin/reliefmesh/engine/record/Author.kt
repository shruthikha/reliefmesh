package reliefmesh.engine.record

import reliefmesh.engine.clock.HybridLogicalClock
import reliefmesh.engine.crypto.PhoneIdentity

/**
 * Everything a phone needs to make an edit: its [clock] for timestamps and its
 * [identity] for signatures. The clock must use the identity's id, so every
 * timestamp names the phone whose key signed it.
 */
class Author(val identity: PhoneIdentity, val clock: HybridLogicalClock) {
    init {
        require(clock.nodeId == identity.nodeId) {
            "Clock id '${clock.nodeId}' must match the identity's id '${identity.nodeId}'"
        }
    }

    val nodeId: String get() = identity.nodeId

    override fun toString(): String = "Author($nodeId)"
}
