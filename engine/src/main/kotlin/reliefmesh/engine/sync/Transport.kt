package reliefmesh.engine.sync

/**
 * One link to one peer, as the engine sees it: a way to send bytes.
 *
 * The engine has no I/O (design rule 5). Whoever owns the real connection
 * (Nearby Connections on Android, a simulated link, HTTP to the cloud)
 * implements this, and calls [SyncSession.onMessage] with each message that
 * arrives. Messages must arrive complete and in order, or not at all.
 *
 * [priority] tells the owner how urgent the message is, so it can put it in
 * the phone's shared [SendQueue] (design rule 6, ADR-013). The owner may send
 * other links' messages first, but never reorder messages on this link.
 */
fun interface Transport {
    fun send(message: ByteArray, priority: SendPriority)
}
