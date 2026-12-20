package reliefmesh.engine.clock

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class HlcTimestampTest {
    @Test
    fun `wall time is compared first`() {
        assertTrue(HlcTimestamp(2, 0, "A") > HlcTimestamp(1, 99, "Z"))
    }

    @Test
    fun `counter breaks ties on equal wall time`() {
        assertTrue(HlcTimestamp(5, 2, "A") > HlcTimestamp(5, 1, "Z"))
    }

    @Test
    fun `node id breaks the final tie`() {
        assertTrue(HlcTimestamp(5, 1, "B") > HlcTimestamp(5, 1, "A"))
    }

    @Test
    fun `negative counter is rejected`() {
        assertThrows<IllegalArgumentException> { HlcTimestamp(5, -1, "A") }
    }
}
