package graycolonycraft.smelt

import graycolonycraft.cook.COOKHOUSE
import graycolonycraft.cook.FIRE
import graycolonycraft.feature.Request
import graycolonycraft.food.item
import org.bukkit.Material

/**
 * Who gets the last coal: the cook. He asks for some only when none is left that he could take. From then on the Smeltery neither takes any nor keeps its own,
 * until a minute after he has asked last: in that time it is fetched for him, or he fetches it.
 */
internal class LastCoal {
    private var askedAt: Int? = null

    /** The [requests] of the colony as they are [now], in ticks. Call it at each look at what is wanted. */
    fun see(now: Int, requests: List<Request>) {
        if (requests.any { it.to?.type == COOKHOUSE && it.count > 0 && FIRE.any { fuel -> fuel.item == it.item } }) askedAt = now
    }

    fun isForCook(now: Int): Boolean = askedAt?.let { now - it <= A_MINUTE } == true

    /** How much of [item] stays in the Smeltery. No charcoal: that is made there for others, and would never leave. */
    fun keeps(item: Material, now: Int): Int = if (item == Material.COAL && !isForCook(now)) AT_HAND else 0

    companion object {
        /** So much coal the Smeltery asks for, and so much stays there. */
        const val AT_HAND = 8
        private const val A_MINUTE = 20 * 60
    }
}
