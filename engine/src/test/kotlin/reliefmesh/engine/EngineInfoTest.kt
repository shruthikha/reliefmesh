package reliefmesh.engine

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** Smoke test: proves the build, the Kotlin compiler and JUnit are all wired up. */
class EngineInfoTest {
    @Test
    fun `describe returns name and version`() {
        assertEquals("ReliefMesh engine v0.1.0", EngineInfo.describe())
    }
}
