package graycolonycraft.skill

import kotlin.random.Random

/** With this as [Learning.chance] a tool feels each use, whatever the skill is. So a test can count them. */
internal object NoLuck : Random() {
    override fun nextBits(bitCount: Int) = 0
}
