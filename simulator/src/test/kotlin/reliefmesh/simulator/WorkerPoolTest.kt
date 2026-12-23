package reliefmesh.simulator

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import reliefmesh.engine.record.Location
import reliefmesh.engine.record.MissingPerson
import reliefmesh.engine.record.RecordCodec
import reliefmesh.engine.record.RescueRequest
import reliefmesh.engine.sync.Workers
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.random.Random

class WorkerPoolTest {
    private val here = Location.ofDegrees(14.5995, 120.9842)

    @Test
    fun `tasks run at the same time, and results come back in input order`() {
        WorkerPool(4).use { pool ->
            // Every task waits until all four have started, so this only
            // finishes if the four really run at the same time.
            val allStarted = CountDownLatch(4)
            val results = pool.map(listOf("a", "b", "c", "d")) { item ->
                allStarted.countDown()
                check(allStarted.await(10, TimeUnit.SECONDS)) { "tasks did not run in parallel" }
                Thread.sleep(if (item == "a") 50L else 0L) // the first item finishes last
                item to Thread.currentThread().name
            }

            assertEquals(listOf("a", "b", "c", "d"), results.map { it.first })
            assertEquals(4, results.map { it.second }.toSet().size, "each task on its own thread")
            assertTrue(results.all { it.second.startsWith("sim-worker-") })
        }
    }

    @Test
    fun `a task that fails throws its own error on the caller's thread`() {
        WorkerPool(2).use { pool ->
            val error = assertThrows<IllegalStateException> {
                pool.map(listOf(1, 2, 3)) { if (it == 2) error("task 2 failed") else it }
            }
            assertEquals("task 2 failed", error.message)
        }
    }

    @Test
    fun `a mesh run is identical with one thread and with a pool of four`() {
        for (seed in 1L..2L) {
            val sequential = runMesh(seed, Workers.SEQUENTIAL)
            val parallel = WorkerPool(4).use { runMesh(seed, it) }
            assertEquals(sequential.size, parallel.size, "seed $seed: event count")
            assertEquals(sequential, parallel, "seed $seed")
        }
    }

    /**
     * Mobility, link breaks, outages and writes during the run, as in
     * FailureTest. Returns every event as "time:pending" and, at the end,
     * every phone's records as bytes and its summary.
     */
    private fun runMesh(seed: Long, workers: Workers): List<String> {
        val scheduler = Scheduler()
        val phones = (1..8).map { SimPhone(it, scheduler, Bandwidth.bytesPerSecond(50_000), workers) }
        val writeRandom = Random(seed * 101 + 3)
        phones.forEach { phone ->
            repeat(10) { i ->
                phone.replica.writeLocal(MissingPerson.create(phone.replica.author, "Person ${phone.number}-$i", here))
            }
            repeat(3) {
                scheduler.at(writeRandom.nextLong(1_000, 100_000)) {
                    phone.replica.writeLocal(RescueRequest.create(phone.replica.author, here, 2))
                }
            }
        }
        val faultRandom = Random(seed * 13 + 5)
        val mobility = Mobility(
            scheduler, phones, Zone(300.0, 300.0), seed, 80.0, Latency.constant(20),
            faults = LinkFaults { faultRandom.nextDouble() < 0.1 },
            outageChancePerStep = 0.02, outageSteps = 1..5,
        )
        mobility.start()

        val trace = mutableListOf<String>()
        while (scheduler.nowMillis < 150_000 && scheduler.runNext()) {
            trace += "${scheduler.nowMillis}:${scheduler.pendingCount}"
        }
        phones.forEach { phone ->
            trace += "phone ${phone.number}: " + phone.replica.records.joinToString { RecordCodec.encode(it).contentToString() }
            trace += "phone ${phone.number} summary: ${phone.replica.summary}"
        }
        return trace
    }
}
