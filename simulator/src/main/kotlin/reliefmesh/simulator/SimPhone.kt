package reliefmesh.simulator

import reliefmesh.engine.clock.HybridLogicalClock
import reliefmesh.engine.crypto.PhoneIdentity
import reliefmesh.engine.record.Author
import reliefmesh.engine.record.Record
import reliefmesh.engine.sync.RecordVerifier
import reliefmesh.engine.sync.Replica
import reliefmesh.engine.sync.Workers

/**
 * One virtual phone: a [Replica] with its own identity and clock, and one
 * [Radio] that every link of this phone sends through.
 *
 * The phone's key is derived from its [number], so the same number always gives
 * the same phone id on every run (design rule 7). Its clock is the scheduler's
 * virtual clock, so the phone sees simulated time, not wall time.
 */
class SimPhone(
    val number: Int,
    scheduler: Scheduler,
    bandwidth: Bandwidth = Bandwidth.UNLIMITED,
    /** Where this phone's links check received records; a shared [WorkerPool] speeds up big runs (ADR-014). */
    val workers: Workers = Workers.SEQUENTIAL,
    /** How received records are checked; a shared [VerifiedRecordCache] speeds up big runs (ADR-018). */
    verifier: RecordVerifier = RecordVerifier.DIRECT,
) {
    private val identity = PhoneIdentity.fromSeed(number.toLong())

    val replica = Replica(Author(identity, HybridLogicalClock(scheduler.clock, identity.nodeId)), verifier)

    /** The phone's single sender, shared by all its links (design rule 6). */
    val radio = Radio(scheduler, bandwidth)

    val nodeId: String get() = identity.nodeId

    /** Where the phone is in its zone. [Mobility] moves it; links depend on it. */
    var position: Position = Position(0.0, 0.0)
        internal set

    /** False while the phone is switched off or out of reach. An offline phone has no links; its records stay. */
    var online: Boolean = true
        internal set

    /** Called after every [writeLocal]. [Mobility] sets it, to pass the news on at once (ADR-019). */
    internal var onLocalWrite: () -> Unit = {}

    /** Saves a record this phone created or edited, and tells [Mobility] so its links can pass it on. */
    fun writeLocal(record: Record) {
        replica.writeLocal(record)
        onLocalWrite()
    }

    override fun toString(): String = "SimPhone($number, $nodeId)"
}
