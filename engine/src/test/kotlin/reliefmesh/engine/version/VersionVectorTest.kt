package reliefmesh.engine.version

import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import reliefmesh.engine.clock.HlcTimestamp

/** Example-based tests, using the X / Y story from the explanation. */
class VersionVectorTest {
    private fun ts(node: String, wall: Long, counter: Int = 0) = HlcTimestamp(wall, counter, node)

    private val x = VersionVector.of(ts("pA", 1003), ts("pB", 1007))
    private val y = VersionVector.of(ts("pA", 1005), ts("pB", 1007), ts("pC", 958))

    @Test
    fun `keeps only the newest edit per phone`() {
        val v = VersionVector.of(ts("pA", 5), ts("pA", 9), ts("pA", 7))
        assertEquals(ts("pA", 9), v["pA"])
        assertEquals(setOf("pA"), v.writers)
    }

    @Test
    fun `newerThan lists the phones the other side is missing edits from`() {
        assertEquals(setOf("pA", "pC"), y.newerThan(x))
        assertEquals(emptySet<String>(), x.newerThan(y))
    }

    @Test
    fun `compare covers all four cases`() {
        assertEquals(Causality.BEFORE, x.compare(y))
        assertEquals(Causality.AFTER, y.compare(x))
        assertEquals(Causality.EQUAL, x.compare(VersionVector.of(ts("pB", 1007), ts("pA", 1003))))

        val concurrent = VersionVector.of(ts("pA", 1009)) // newer pA, but no pB
        assertEquals(Causality.CONCURRENT, concurrent.compare(x))
    }

    @Test
    fun `merge takes the newest entry per phone`() {
        val merged = x.merge(VersionVector.of(ts("pA", 1009), ts("pD", 1)))
        assertEquals(VersionVector.of(ts("pA", 1009), ts("pB", 1007), ts("pD", 1)), merged)
    }

    @Test
    fun `covers is true for a seen edit and any older edit from the same phone`() {
        assertTrue(x.covers(ts("pA", 1003)))
        assertTrue(x.covers(ts("pA", 1000)))
        assertFalse(x.covers(ts("pA", 1003, counter = 1)))
        assertFalse(x.covers(ts("pC", 1)))
    }

    @Test
    fun `withSeen ignores an edit already covered`() {
        assertSame(x, x.withSeen(ts("pA", 1000)))
        assertEquals(ts("pA", 2000), x.withSeen(ts("pA", 2000))["pA"])
    }

    @Test
    fun `survives a Protobuf round trip`() {
        val bytes = ProtoBuf.encodeToByteArray(VersionVector.serializer(), y)
        assertEquals(y, ProtoBuf.decodeFromByteArray(VersionVector.serializer(), bytes))
        assertEquals(VersionVector.EMPTY, ProtoBuf.decodeFromByteArray(VersionVector.serializer(), byteArrayOf()))
    }
}
