package reliefmesh.simulator

import reliefmesh.engine.sync.Workers
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicInteger

/**
 * A fixed pool of worker threads for the engine's pure, expensive work:
 * checking the signatures of received records (ADR-014).
 *
 * Fork-join: [map] hands every task to the pool, waits until all are done,
 * and returns the results in input order, however the threads interleaved.
 * The caller (one simulator event) then applies them in that order, so a run
 * is the same with 1 thread or 8 (design rule 7). Virtual time does not move
 * while the event waits: the pool only makes the run faster on the wall clock.
 *
 * One pool serves every simulated phone; [map] is only called from the
 * scheduler's thread. Threads are daemons, so a forgotten pool does not keep
 * the JVM alive, but [close] it when the run ends.
 */
class WorkerPool(val threads: Int) : Workers, AutoCloseable {
    init {
        require(threads >= 1) { "a pool needs at least one thread: $threads" }
    }

    private val executor: ExecutorService = Executors.newFixedThreadPool(threads, DaemonThreads())

    override fun <T, R> map(items: List<T>, task: (T) -> R): List<R> {
        // One item is not worth a hand-off to another thread.
        if (items.size <= 1) return items.map(task)
        val futures: List<Future<R>> = items.map { item -> executor.submit<R> { task(item) } }
        return futures.map { future ->
            try {
                future.get()
            } catch (e: ExecutionException) {
                throw e.cause ?: e // a task failed: rethrow its own error on the caller's thread
            }
        }
    }

    override fun close() {
        executor.shutdownNow()
    }

    override fun toString(): String = "WorkerPool($threads threads)"

    private class DaemonThreads : java.util.concurrent.ThreadFactory {
        private val count = AtomicInteger()

        override fun newThread(task: Runnable): Thread =
            Thread(task, "sim-worker-${count.incrementAndGet()}").apply { isDaemon = true }
    }
}
