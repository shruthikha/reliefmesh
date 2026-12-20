package reliefmesh.engine

import reliefmesh.engine.clock.Clock
import reliefmesh.engine.clock.HybridLogicalClock
import reliefmesh.engine.crypto.PhoneIdentity
import reliefmesh.engine.record.Author
import java.util.concurrent.ConcurrentHashMap

/*
 * Test phones with fixed keys: the same seed always gives the same identity,
 * so tests are repeatable (design rule 7). Identities are cached because
 * property tests create the same phones thousands of times.
 */

private val identities = ConcurrentHashMap<Long, PhoneIdentity>()

fun testIdentity(seed: Long): PhoneIdentity = identities.computeIfAbsent(seed) { PhoneIdentity.fromSeed(it) }

/** A phone with identity number [seed] whose clock reads [clock]. */
fun testAuthor(seed: Long, clock: Clock): Author {
    val identity = testIdentity(seed)
    return Author(identity, HybridLogicalClock(clock, identity.nodeId))
}
