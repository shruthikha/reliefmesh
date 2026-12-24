package reliefmesh.simulator

import reliefmesh.engine.record.RecordId

/**
 * Watches what links do, for metrics (ADR-016). An observer must be passive:
 * it may read what it is given, but must not schedule events, draw random
 * numbers or change any phone. Then a run with an observer is the same run
 * as one without, event for event (design rule 7).
 *
 * Every method has an empty default, so an observer implements only what it needs.
 */
interface LinkObserver {
    /** A sync started between [a] and [b], on a new link or a resync. */
    fun syncStarted(a: SimPhone, b: SimPhone) {}

    /** [from]'s radio finished sending a message of [bytes] bytes that carried [records] records. */
    fun messageSent(from: SimPhone, bytes: Int, records: Int) {}

    /** A fault broke a link (LinkFaults); the message and anything in flight are lost. */
    fun linkBroke() {}

    /**
     * [to] processed a Records message. [changed] are the ids it learned
     * something about: records it did not hold, or newer edits of records it
     * did. [redundant] counts records that told it nothing new.
     */
    fun recordsDelivered(to: SimPhone, changed: List<RecordId>, redundant: Int) {}

    companion object {
        /** Watches nothing. */
        val NONE: LinkObserver = object : LinkObserver {}
    }
}
