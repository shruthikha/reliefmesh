package reliefmesh.engine.sync

/**
 * Runs independent tasks, perhaps in parallel, and returns their results in
 * the order of the inputs (ADR-014).
 *
 * The engine starts no threads itself. Whoever owns the engine supplies this:
 * the simulator plugs in a thread pool, and [SEQUENTIAL] runs everything on the
 * caller's thread.
 *
 * Callers must only pass pure tasks: tasks that read shared state that nothing
 * writes meanwhile, and write nothing shared. Then the order in which tasks run
 * cannot change the results, and the caller applies them in input order, so
 * the outcome is the same as running them one by one.
 */
interface Workers {
    fun <T, R> map(items: List<T>, task: (T) -> R): List<R>

    companion object {
        /** Runs every task on the caller's thread, one after another. */
        val SEQUENTIAL: Workers = object : Workers {
            override fun <T, R> map(items: List<T>, task: (T) -> R): List<R> = items.map(task)

            override fun toString(): String = "Workers.SEQUENTIAL"
        }
    }
}
