package reliefmesh.engine.record

import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoIntegerType
import kotlinx.serialization.protobuf.ProtoNumber
import kotlinx.serialization.protobuf.ProtoType
import kotlin.math.roundToInt

/**
 * A GPS position stored as whole numbers of micro-degrees (degrees x 1,000,000).
 *
 * Why not Double? Whole numbers are exact (no rounding surprises when comparing
 * or merging), and they encode in fewer bytes. One micro-degree is about 11 cm,
 * far more precise than phone GPS.
 *
 * ProtoIntegerType.SIGNED uses "zigzag" encoding: small negative numbers stay
 * small. Without it, any negative number (southern or western hemisphere)
 * would always take 10 bytes.
 */
@Serializable
data class Location(
    @ProtoNumber(1) @ProtoType(ProtoIntegerType.SIGNED) val latE6: Int,
    @ProtoNumber(2) @ProtoType(ProtoIntegerType.SIGNED) val lonE6: Int,
) {
    init {
        require(latE6 in -90_000_000..90_000_000) { "latitude out of range: $latE6" }
        require(lonE6 in -180_000_000..180_000_000) { "longitude out of range: $lonE6" }
    }

    override fun toString(): String = "(${latE6 / 1e6}, ${lonE6 / 1e6})"

    companion object {
        fun ofDegrees(latitude: Double, longitude: Double): Location =
            Location((latitude * 1e6).roundToInt(), (longitude * 1e6).roundToInt())
    }
}
