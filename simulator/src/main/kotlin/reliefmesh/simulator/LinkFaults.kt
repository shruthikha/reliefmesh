package reliefmesh.simulator

import kotlin.random.Random

/**
 * Decides, each time a link is about to carry a message, whether the link
 * breaks instead. A break closes the whole link, and anything in flight on it
 * is lost (ADR-010).
 *
 * This models a link breaking, not one message vanishing. The Transport
 * contract says messages arrive complete and in order, or not at all. If a
 * single message were dropped and later ones still arrived, a receiver could
 * accept a Done for records it never got.
 */
fun interface LinkFaults {
    fun breaksBeforeNextMessage(): Boolean

    companion object {
        /** Links never break. */
        val NONE = LinkFaults { false }

        /** Each message breaks the link with probability [chance], drawn from [random] so the run stays seeded. */
        fun seeded(random: Random, chance: Double): LinkFaults {
            require(chance in 0.0..1.0) { "chance must be between 0 and 1: $chance" }
            return LinkFaults { random.nextDouble() < chance }
        }
    }
}
