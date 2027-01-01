package graycolonycraft.skill

import kotlin.random.Random

/** With this as [Learning.chance] no skill saves a tool, so that a test can count its uses. Unbreaking goes by chance as ever. */
internal object NoLuck : Random() {
    override fun nextBits(bitCount: Int) = Default.nextBits(bitCount)
    override fun nextDouble() = 0.0
}
